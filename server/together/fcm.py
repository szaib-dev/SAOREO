"""FCM carries wake signals only. Pairing endpoints supply the actual content."""
import asyncio
import logging
import os
import time
from dataclasses import dataclass
from email.utils import parsedate_to_datetime
from enum import Enum
from functools import partial

import aiohttp


logger = logging.getLogger(__name__)


class PushStatus(Enum):
    SENT = 'sent'
    RETRY = 'retry'
    INVALID_TOKEN = 'invalid_token'
    FAILED = 'failed'


@dataclass(frozen=True)
class PushResult:
    status: PushStatus
    retry_after: float = 0


def retry_delay(value):
    if not value:
        return 0
    try:
        return max(0, int(value))
    except ValueError:
        try:
            return max(0, parsedate_to_datetime(value).timestamp() - time.time())
        except (ValueError, OverflowError):
            return 0


class FcmSender:
    def __init__(self):
        self.credentials = None
        self.project = os.environ.get('TOGETHER_FCM_PROJECT', '')
        path = os.environ.get('GOOGLE_APPLICATION_CREDENTIALS')
        if path:
            try:
                from google.oauth2.service_account import Credentials
                self.credentials = Credentials.from_service_account_file(
                    path, scopes=['https://www.googleapis.com/auth/firebase.messaging'])
                self.project = self.project or self.credentials.project_id
            except (ImportError, OSError, ValueError) as error:
                logger.error('event=fcm_configuration_failed error=%s', type(error).__name__)
        self.lock = asyncio.Lock()
        self.http = None
        self.chat_diagnostics = os.environ.get('TOGETHER_PUSH_DIAGNOSTICS') == '1'
        if os.environ.get('TOGETHER_PUSH_DIAGNOSTICS', '1') != '0':
            logging.basicConfig(level=logging.WARNING)
            logger.setLevel(logging.INFO)
        logger.info('FCM configured=%s', bool(self.credentials and self.project))

    async def close(self):
        if self.http is not None:
            await self.http.close()
            self.http = None

    async def send(self, token, identifier, ttl):
        data = {'type': 'chat_wake'} if identifier is None else {'type': 'call_wake', 'ring': identifier}
        return await self.send_data(token, data, min(ttl, 86400 if identifier is None else 30), 'HIGH')

    async def wake_receipts(self, token):
        # Receipt-only synchronization has no user-visible alert.
        return await self.send_data(token, {'type': 'chat_wake'}, 86400, 'NORMAL')

    async def resolve_ring(self, token, identifier):
        return await self.send_data(token, {'type': 'call_resolved', 'ring': identifier}, 30, 'HIGH')

    async def send_data(self, token, data, ttl, priority):
        call_id = data.get('ring', '-')
        log_submission = call_id != '-' or self.chat_diagnostics
        if not self.credentials or not self.project or ttl <= 0:
            logger.warning('event=fcm_skipped call_id=%s type=%s reason=%s', call_id, data['type'],
                           'expired' if ttl <= 0 else 'unconfigured')
            return PushResult(PushStatus.FAILED)
        started = time.monotonic()
        try:
            async with self.lock:
                if not self.credentials.valid:
                    from google.auth.transport.requests import Request
                    # A cancelled network attempt must not leave a request thread
                    # mutating the credential object currently used by another task.
                    refreshed = self.credentials.with_scopes(self.credentials.scopes)
                    await asyncio.to_thread(refreshed.refresh, partial(Request(), timeout=3))
                    self.credentials = refreshed
                access = self.credentials.token
            ttl -= int(time.monotonic() - started)
            if ttl <= 0:
                return PushResult(PushStatus.FAILED)
            if log_submission:
                logger.info('event=fcm_submission call_id=%s type=%s priority=%s ttl_s=%d',
                            call_id, data['type'], priority, ttl)
            if self.http is None:
                self.http = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8))
            started = time.monotonic()
            async with self.http.post(f'https://fcm.googleapis.com/v1/projects/{self.project}/messages:send',
                        headers={'Authorization': f'Bearer {access}'}, json={'message': {
                            'token': token, 'data': data,
                            'android': {'priority': priority, 'ttl': f'{ttl}s',
                                        'restricted_package_name': 'com.codetic.saoreo'}}}) as response:
                if log_submission:
                    logger.info('event=fcm_response call_id=%s type=%s http=%s ms=%d',
                                call_id, data['type'], response.status, (time.monotonic() - started) * 1000)
                if response.status == 200:
                    return PushResult(PushStatus.SENT)
                if response.status == 401:
                    async with self.lock:
                        if self.credentials.token == access:
                            self.credentials.token = None
                    logger.warning('event=fcm_auth_rejected call_id=%s', call_id)
                    return PushResult(PushStatus.RETRY)
                if response.status in (400, 403, 404):
                    try:
                        details = (await response.json(content_type=None)).get('error', {}).get('details', [])
                    except (ValueError, AttributeError):
                        details = []
                    if any(item.get('errorCode') in ('UNREGISTERED', 'SENDER_ID_MISMATCH') for item in details):
                        return PushResult(PushStatus.INVALID_TOKEN)
                    if any(v.get('field') == 'message.token' for item in details for v in item.get('fieldViolations', [])):
                        return PushResult(PushStatus.INVALID_TOKEN)
                if response.status == 429 or 500 <= response.status < 600:
                    minimum = 60 if response.status == 429 else 0
                    return PushResult(PushStatus.RETRY, max(minimum, retry_delay(response.headers.get('Retry-After'))))
                logger.warning('event=fcm_rejected call_id=%s http=%s', call_id, response.status)
                return PushResult(PushStatus.FAILED)
        except Exception as error:
            logger.warning('event=fcm_failed call_id=%s error=%s', call_id, type(error).__name__)
            return PushResult(PushStatus.RETRY)

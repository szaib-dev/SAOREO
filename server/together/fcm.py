"""FCM carries wake signals only. Pairing endpoints supply the actual content."""
import asyncio
import logging
import os
import time
from dataclasses import dataclass
from email.utils import parsedate_to_datetime
from enum import Enum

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
            from google.oauth2.service_account import Credentials
            self.credentials = Credentials.from_service_account_file(
                path, scopes=['https://www.googleapis.com/auth/firebase.messaging'])
            self.project = self.project or self.credentials.project_id
        self.lock = asyncio.Lock()
        self.http = None
        if os.environ.get('TOGETHER_PUSH_DIAGNOSTICS') == '1':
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
        return await self.send_data(token, {'type': 'call_resolved', 'ring': identifier}, 30, 'NORMAL')

    async def send_data(self, token, data, ttl, priority):
        if self.credentials is None or ttl <= 0:
            return PushResult(PushStatus.FAILED)
        try:
            async with self.lock:
                if not self.credentials.valid:
                    from google.auth.transport.requests import Request
                    await asyncio.to_thread(self.credentials.refresh, Request())
                access = self.credentials.token
            logger.info('FCM wake submission type=%s priority=%s', data['type'], priority)
            if self.http is None:
                self.http = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8))
            started = time.monotonic()
            async with self.http.post(f'https://fcm.googleapis.com/v1/projects/{self.project}/messages:send',
                        headers={'Authorization': f'Bearer {access}'}, json={'message': {
                            'token': token, 'data': data,
                            'android': {'priority': priority, 'ttl': f'{ttl}s',
                                        'restricted_package_name': 'com.codetic.saoreo'}}}) as response:
                logger.info('FCM wake response type=%s HTTP %s ms=%d',
                            data['type'], response.status, (time.monotonic() - started) * 1000)
                if response.status == 200:
                    return PushResult(PushStatus.SENT)
                if response.status in (403, 404):
                    data = await response.json(content_type=None)
                    details = data.get('error', {}).get('details', [])
                    if any(item.get('errorCode') in ('UNREGISTERED', 'SENDER_ID_MISMATCH') for item in details):
                        return PushResult(PushStatus.INVALID_TOKEN)
                if response.status == 429 or 500 <= response.status < 600:
                    minimum = 60 if response.status == 429 else 0
                    return PushResult(PushStatus.RETRY, max(minimum, retry_delay(response.headers.get('Retry-After'))))
                logger.warning('FCM wake rejected with HTTP %s', response.status)
                return PushResult(PushStatus.FAILED)
        except Exception as error:
            logger.warning('FCM wake failed: %s', type(error).__name__)
            return PushResult(PushStatus.RETRY)

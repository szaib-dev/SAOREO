"""Version 1 ephemeral conversations. The relay keeps opaque envelopes in memory only."""

import asyncio
import re
import secrets
from asyncio import IncompleteReadError
from dataclasses import dataclass, field

from aiohttp import web

SESSION_LIFETIME_MS = 15 * 60 * 1000
UNVIEWED_LIFETIME_MS = 5 * 60 * 1000
VIEWED_LIFETIME_MS = 8 * 1000
MEDIA_VIEWED_LIFETIME_MS = 30 * 1000
MAX_MEDIA_ENVELOPE = 4_200_000
MAX_ROOM_MEDIA_BYTES = 12_000_000
MAX_TOTAL_MEDIA_BYTES = 24_000_000


@dataclass
class VanishMessage:
    sender: str
    envelope: str
    created: int
    expires: int
    media: str | None = None


@dataclass
class VanishRoom:
    id: str
    request_id: str
    expires: int
    messages: dict[str, VanishMessage] = field(default_factory=dict)
    seen: set[str] = field(default_factory=set)


class VanishSessions:
    def __init__(self, pairing, clock, valid_envelope):
        self.pairing = pairing
        self.clock = clock
        self.valid_envelope = valid_envelope
        self.rooms: dict[str, VanishRoom] = {}
        self.uploads = 0
        self.retired: dict[tuple[str, str], int] = {}

    def close(self, conversation):
        previous = self.rooms.pop(conversation, None)
        if previous:
            self.retired[conversation, previous.request_id] = self.clock() + SESSION_LIFETIME_MS

    def room(self, conversation):
        room = self.rooms.get(conversation)
        now = self.clock()
        if room and room.expires <= now:
            self.close(conversation)
            return None
        if room:
            for key, value in list(room.messages.items()):
                if value.expires <= now:
                    del room.messages[key]
        return room

    async def sweep(self):
        while True:
            await asyncio.sleep(2)
            for conversation in tuple(self.rooms):
                self.room(conversation)
            now = self.clock()
            for key, expiry in list(self.retired.items()):
                if expiry <= now:
                    del self.retired[key]

    def authenticate(self, request):
        device = self.pairing.device_id(request)
        record = self.pairing.device(device)
        conversation = self.pairing.conversation(device)
        partner = record[1] if record else None
        paired = self.pairing.device(partner) if partner else None
        if not conversation or not paired or paired[1] != device or self.pairing.conversation(partner) != conversation:
            raise web.HTTPForbidden(text="Secure pairing required")
        return device, partner, conversation

    async def media(self, request):
        device, _, conversation = self.authenticate(request)
        self.pairing.service.limit(("vanish-media-v1", device), 24, 60)
        session, ident = request.match_info["session"], request.match_info["id"]
        if not all(re.fullmatch(r"[a-f0-9]{32}", value) for value in (session, ident)):
            raise web.HTTPBadRequest(text="Invalid media identifier")
        room = self.room(conversation)
        if not room or room.id != session:
            raise web.HTTPNotFound()
        message = room.messages.get(ident)
        if request.method == "GET":
            if not message or message.media is None:
                raise web.HTTPNotFound()
            return web.Response(text=message.media, headers={"Cache-Control": "no-store"})
        metadata = request.headers.get("X-Vanish-Envelope")
        if not self.valid_envelope(metadata, 1024):
            raise web.HTTPBadRequest(text="Invalid encrypted metadata")
        size = request.content_length
        if not size or size > MAX_MEDIA_ENVELOPE:
            raise web.HTTPRequestEntityTooLarge(max_size=MAX_MEDIA_ENVELOPE, actual_size=size or 0)
        if self.uploads >= 3:
            raise web.HTTPTooManyRequests()
        self.uploads += 1
        try:
            async with asyncio.timeout(20):
                body = (await request.content.readexactly(size)).decode("ascii")
        except (IncompleteReadError, TimeoutError, UnicodeError):
            raise web.HTTPBadRequest(text="Invalid encrypted media")
        finally:
            self.uploads -= 1
        if not self.valid_envelope(body, MAX_MEDIA_ENVELOPE):
            raise web.HTTPBadRequest(text="Invalid encrypted media")
        if room is not self.room(conversation):
            raise web.HTTPConflict(text="Session is closed")
        message = room.messages.get(ident)
        if message:
            if message.sender != device or message.envelope != metadata or message.media != body:
                raise web.HTTPConflict(text="Message identifier is already used")
            return web.json_response({"ok": True})
        if ident in room.seen:
            raise web.HTTPConflict(text="Message has expired")
        room_size = sum(len(msg.media or "") for msg in room.messages.values())
        total_size = sum(len(msg.media or "") for active in self.rooms.values() for msg in active.messages.values())
        if (len(room.messages) >= 48 or len(room.seen) >= 512
                or room_size + size > MAX_ROOM_MEDIA_BYTES or total_size + size > MAX_TOTAL_MEDIA_BYTES):
            raise web.HTTPTooManyRequests()
        now = self.clock()
        room.seen.add(ident)
        room.messages[ident] = VanishMessage(device, metadata, now,
            min(room.expires, now + UNVIEWED_LIFETIME_MS), body)
        return web.json_response({"ok": True})

    async def handle(self, request):
        device, partner, conversation = self.authenticate(request)
        self.pairing.service.limit(("vanish-v1", device), 100, 60)
        data = await request.json()
        if not isinstance(data, dict):
            raise web.HTTPBadRequest(text="Invalid request")
        operation = data.get("operation")
        session = data.get("session")
        if operation != "state" and (not isinstance(session, str) or not re.fullmatch(r"[a-f0-9]{32}", session)):
            raise web.HTTPBadRequest(text="Invalid session")
        now = self.clock()
        room = self.room(conversation)
        changed = False
        if operation == "start":
            if (conversation, session) in self.retired:
                raise web.HTTPConflict(text="Session is closed")
            if room is None:
                if len(self.rooms) >= 128 or len(self.retired) >= 4096:
                    raise web.HTTPTooManyRequests()
                room = VanishRoom(secrets.token_hex(16), session, now + SESSION_LIFETIME_MS)
                self.rooms[conversation] = room
                changed = True
        elif operation == "state":
            pass
        elif operation in ("end", "message", "viewed"):
            if room is None or room.id != session:
                raise web.HTTPConflict(text="Session is closed")
            if operation == "end":
                self.close(conversation)
                room = None
                changed = True
            else:
                ident = data.get("id")
                if not isinstance(ident, str) or not re.fullmatch(r"[a-f0-9]{32}", ident):
                    raise web.HTTPBadRequest(text="Invalid message")
                message = room.messages.get(ident)
                if operation == "viewed":
                    if message and message.sender != device:
                        lifetime = MEDIA_VIEWED_LIFETIME_MS if message.media is not None else VIEWED_LIFETIME_MS
                        message.expires = min(message.expires, now + lifetime)
                else:
                    envelope = data.get("envelope")
                    if not self.valid_envelope(envelope, 4300):
                        raise web.HTTPBadRequest(text="Invalid encrypted message")
                    if message:
                        if message.sender != device or message.envelope != envelope:
                            raise web.HTTPConflict(text="Message identifier is already used")
                    else:
                        if ident in room.seen:
                            raise web.HTTPConflict(text="Message has expired")
                        if len(room.messages) >= 48 or len(room.seen) >= 512:
                            raise web.HTTPTooManyRequests()
                        room.seen.add(ident)
                        room.messages[ident] = VanishMessage(device, envelope, now,
                            min(room.expires, now + UNVIEWED_LIFETIME_MS))
        else:
            raise web.HTTPBadRequest(text="Unknown operation")
        if changed:
            await asyncio.gather(self.pairing.send_status(device), self.pairing.send_status(partner))
        # A concurrent request can end a room while status is being delivered.
        room = self.room(conversation)
        if not room or (operation != "start" and operation != "state" and room.id != session):
            return web.json_response({"session": None, "messages": []})
        now = self.clock()
        return web.json_response({
            "session": room.id, "remaining": max(0, room.expires - now),
            "messages": [{"id": ident, "own": message.sender == device, "envelope": message.envelope,
                          "remaining": max(0, message.expires - now), "media": message.media is not None}
                         for ident, message in room.messages.items()],
        })

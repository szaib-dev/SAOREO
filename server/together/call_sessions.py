"""Durable call setup and teardown. Room credentials are derived and scoped to a participant."""
import asyncio
import base64
import hashlib
import hmac
import json
import secrets

from aiohttp import web

SETUP_MS = 45_000
ACCEPT_RECOVERY_MS = 12_000
MEDIA_RECOVERY_MS = 55_000
IDLE_LEASE_MS = 30 * 60_000
PROGRESS = ('waiting', 'attached', 'verified', 'connected')


class CallSessions:
    def __init__(self, pairing, clock):
        self.pairing = pairing
        self.clock = clock
        self.active = {}
        self.tasks = {}

    @property
    def db(self):
        return self.pairing.db

    def load(self):
        with self.db:
            self.db.executescript("""
                CREATE TABLE IF NOT EXISTS call_session(id TEXT PRIMARY KEY, document TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS call_session_key(id INTEGER PRIMARY KEY CHECK(id=1), key BLOB NOT NULL);
            """)
            self.db.execute('INSERT OR IGNORE INTO call_session_key VALUES(1,?)', (secrets.token_bytes(32),))
        self.key = self.db.execute('SELECT key FROM call_session_key WHERE id=1').fetchone()[0]
        for (document,) in self.db.execute('SELECT document FROM call_session'):
            call = json.loads(document)
            self.active[call['id']] = call
            self.arm(call)

    async def close(self):
        tasks = list(self.tasks.values())
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)

    def for_device(self, device):
        conversation = self.pairing.conversation(device)
        return next((c for c in self.active.values()
                     if c['conversation'] == conversation and device in c['participants']), None)

    def by_room(self, room):
        return next((c for c in self.active.values() if c.get('room') and c['room']['id'] == room), None)

    def persist(self, call):
        call['revision'] = call.get('revision', 0) + 1
        with self.db:
            self.db.execute('INSERT OR REPLACE INTO call_session VALUES(?,?)',
                            (call['id'], json.dumps(call, separators=(',', ':'))))

    def accept(self, ring, conversation):
        now = self.clock()
        call = dict(id=ring.id, conversation=conversation, participants=[ring.sender, ring.recipient],
                    kind=ring.kind.removesuffix('_silent'), started=ring.expires - 30_000,
                    accepted=now, lastSeen=now, deadline=now + ACCEPT_RECOVERY_MS, phase='accepted',
                    progress=['waiting', 'waiting'], recovering=[], room=None)
        self.active[ring.id] = call
        self.persist(call)
        self.arm(call)
        return call

    def credential(self, label):
        digest = hmac.new(self.key, label.encode(), hashlib.sha256).digest()
        return base64.urlsafe_b64encode(digest).rstrip(b'=').decode()

    def reserve_room(self, identifier, participants):
        service = self.pairing.service
        room = service.new_room()
        room.paired_devices = tuple(participants)
        room.invitation = self.credential(f"invite:{identifier}")
        for device in participants:
            member = service.member(room, self.pairing.device(device)[0])
            member.token = self.credential(f"member:{identifier}:{member.id}")
        return room

    def prepare(self, call, room=None):
        if self.active.get(call['id']) is not call or call['room'] or call['deadline'] <= self.clock():
            return
        if room is None:
            room = self.reserve_room(call['id'], call['participants'])
        room.call_session = call['id']
        room.preparing_call = False
        members = sorted(room.members.values(), key=lambda member: member.ordinal)
        call.update(room=dict(id=room.id, members=[dict(id=m.id, name=m.name) for m in members]),
                    progress=['attached' if m.ws is not None else 'waiting' for m in members],
                    phase='attaching', deadline=self.clock() + SETUP_MS)
        self.persist(call)
        self.arm(call)

    def restore_room(self, call):
        service = self.pairing.service
        details = call['room']
        room = service.rooms.get(details['id'])
        if room is None:
            room = service.restore_call_room(details['id'], self.credential(f"invite:{call['id']}"), call['id'])
            room.paired_devices = tuple(call['participants'])
            for ordinal, detail in enumerate(details['members']):
                service.restore_call_member(room, detail['id'], detail['name'], ordinal,
                                            self.credential(f"member:{call['id']}:{detail['id']}"))
        return room

    def view(self, call, device):
        index = call['participants'].index(device)
        result = dict(id=call['id'], phase=call['phase'], revision=call.get('revision', 0), kind=call['kind'], incoming=index == 1,
                      started=call['started'], acceptedAgo=max(0, self.clock() - call['accepted']),
                      remaining=max(0, call['deadline'] - self.clock()) if call['deadline'] else None)
        if call['room']:
            room = self.restore_room(call)
            member = room.members[call['room']['members'][index]['id']]
            result['launch'] = dict(type='pairLaunch', id=call['id'], kind=call['kind'],
                                    incoming=index == 1, started=call['started'],
                                    acceptedAgo=result['acceptedAgo'], ticket=self.pairing.service.ticket(room, member))
        return result

    def terminal(self, device, identifier):
        row = self.db.execute('SELECT conversation,sender,kind,outcome FROM paired_call WHERE id=? AND ended IS NOT NULL',
                              (identifier,)).fetchone()
        # A legacy room records acceptance as a completed invitation, not an ended call.
        if row and row[0] == self.pairing.conversation(device) and row[3] != 'accepted':
            return dict(id=identifier, phase='ended' if row[3] in ('ended', 'cancelled', 'declined') else 'failed',
                        outcome=row[3], incoming=row[1] != device, kind=row[2].removesuffix('_silent'))
        return None

    async def publish(self, call):
        await asyncio.gather(*(self.pairing.send_status(device) for device in call['participants']))

    def arm(self, call):
        previous = self.tasks.pop(call['id'], None)
        if previous and previous is not asyncio.current_task():
            previous.cancel()
        if call['deadline']:
            self.tasks[call['id']] = asyncio.create_task(self.expire(call))

    async def expire(self, call):
        while self.active.get(call['id']) is call and call['deadline']:
            remaining = call['deadline'] - self.clock()
            if remaining <= 0:
                await self.finish(call, 'failed')
                return
            await asyncio.sleep(remaining / 1000)

    def heartbeat(self, room):
        call = self.by_room(room.id)
        if call and self.clock() - call.get('lastSeen', 0) >= 30_000:
            call['lastSeen'] = self.clock()
            self.persist(call)

    async def expire_idle(self):
        now = self.clock()
        for call in list(self.active.values()):
            if not call['deadline'] and now - call.get('lastSeen', call['accepted']) > IDLE_LEASE_MS:
                await self.finish(call, 'failed')

    async def room_attached(self, room, member):
        call = self.by_room(room.id)
        if call:
            self.heartbeat(room)
            if call['progress'][member.ordinal] == 'waiting':
                await self.advance(call, member.ordinal, 'attached')

    async def advance(self, call, index, phase):
        if call['deadline'] and self.clock() >= call['deadline']:
            await self.finish(call, 'failed')
            return
        current = call['progress'][index]
        if phase == 'reconnecting':
            if current != 'connected' or index in call['recovering']:
                return
            call['recovering'].append(index)
        elif phase in PROGRESS:
            before, after = PROGRESS.index(current), PROGRESS.index(phase)
            if after > before + 1:
                raise web.HTTPConflict(text='Earlier call stage is missing')
            if after <= before and not (phase == 'connected' and index in call['recovering']):
                return
            if after > before:
                call['progress'][index] = phase
            if phase == 'connected' and index in call['recovering']:
                call['recovering'].remove(index)
        else:
            raise web.HTTPBadRequest(text='Unknown call stage')
        if all(item == 'connected' for item in call['progress']):
            if call['recovering']:
                if call['phase'] != 'reconnecting':
                    call['deadline'] = self.clock() + MEDIA_RECOVERY_MS
                call['phase'] = 'reconnecting'
            else:
                call.update(phase='connected', deadline=0)
        elif all(item in ('verified', 'connected') for item in call['progress']):
            call['phase'] = 'connecting'
        elif all(item != 'waiting' for item in call['progress']):
            call['phase'] = 'verifying'
        call['lastSeen'] = self.clock()
        self.persist(call)
        self.arm(call)
        await self.publish(call)

    async def finish(self, call, outcome):
        if self.active.pop(call['id'], None) is None:
            return
        task = self.tasks.pop(call['id'], None)
        if task and task is not asyncio.current_task():
            task.cancel()
        with self.db:
            self.db.execute('DELETE FROM call_session WHERE id=?', (call['id'],))
            self.db.execute('UPDATE paired_call SET ended=?,outcome=? WHERE id=?',
                            (self.pairing.next_call_end(), outcome, call['id']))
        room = self.pairing.service.rooms.pop(call['room']['id'], None) if call['room'] else None
        for device in call['participants']:
            terminal = self.terminal(device, call['id'])
            if terminal:
                await self.pairing.send(device, dict(type='callTerminal', **terminal))
        if room:
            await asyncio.gather(*(member.ws.close(code=4004, message=b'Paired call ended')
                                   for member in room.members.values() if member.ws), return_exceptions=True)
        await self.publish(call)

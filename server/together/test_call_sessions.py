import asyncio
import secrets
import unittest

from aiohttp import WSMsgType

import test_pairing


class CallSessionTests(unittest.IsolatedAsyncioTestCase):
    asyncSetUp = test_pairing.PairingTests.asyncSetUp
    asyncTearDown = test_pairing.PairingTests.asyncTearDown
    start_server = test_pairing.PairingTests.start_server
    auth = test_pairing.PairingTests.auth
    post = test_pairing.PairingTests.post
    link = test_pairing.PairingTests.link
    pair = test_pairing.PairingTests.pair
    socket = test_pairing.PairingTests.socket
    event = test_pairing.PairingTests.event

    async def command(self, device, identifier, operation, **fields):
        return await self.post('call', device, id=identifier, type=operation, **fields)

    async def attach(self, ticket, attempt):
        socket = await self.client.ws_connect('/together/ws')
        await socket.send_json(dict(room=ticket['room'], token=ticket['token'], protocol=3))
        async with asyncio.timeout(3):
            attached = await socket.receive_json()
        self.assertEqual((attached['type'], attached['member'], attached['session']),
                         ('roomAttached', ticket['member'], attempt))
        return socket

    async def test_ringing_room_reuses_sockets_after_crossed_dial(self):
        await self.pair()
        identifier = secrets.token_hex(8)
        status, reply = await self.command(self.a, identifier, 'ring', kind='video', warmCall=True)
        self.assertEqual(200, status)
        first = reply['ring']['warmTicket']
        status, crossed = await self.command(self.b, secrets.token_hex(8), 'ring', kind='audio', warmCall=True)
        self.assertEqual(200, status)
        self.assertEqual(identifier, crossed['ring']['id'])
        self.assertTrue(crossed['ring']['incoming'])
        second = crossed['ring']['warmTicket']
        self.assertEqual(first['room'], second['room'])
        self.assertNotEqual(first['token'], second['token'])
        sockets = []
        try:
            for ticket in (first, second):
                socket = await self.client.ws_connect('/together/ws')
                sockets.append(socket)
                await socket.send_json(dict(room=ticket['room'], token=ticket['token'], protocol=3))
                await self.event(socket, 'state')
                await socket.send_json(dict(type='call', active=True, mic=True, camera=True))
            left, right = sockets
            state = await self.event(left, 'state', lambda s: all(m['call'] for m in s['members']))
            self.assertTrue(all(not m['mic'] and not m['camera'] for m in state['members']))
            await left.send_json(dict(type='signal', payload=dict(type='authHello', nonce='probe')))
            await self.event(right, 'signal', lambda s: s['payload']['nonce'] == 'probe')
            status, accepted = await self.command(self.b, identifier, 'answer', accepted=True, recoverable=True)
            self.assertEqual(200, status)
            self.assertEqual(second['token'], accepted['call']['launch']['ticket']['token'])
            self.assertEqual(first['room'], accepted['call']['launch']['ticket']['room'])
            for device in (self.a, self.b):
                self.assertEqual(200, (await self.command(device, identifier, 'progress', stage='verified'))[0])
            await left.send_json(dict(type='call', active=True, mic=True, camera=True))
            await self.event(right, 'state', lambda s: any(m['camera'] and m['mic'] for m in s['members']))
        finally:
            for socket in sockets:
                await socket.close()

    async def test_accept_offline_retry_attach_and_recover_after_server_restart(self):
        await self.pair()
        attempt = secrets.token_hex(8)
        self.assertEqual(200, (await self.command(self.a, attempt, 'ring', kind='video'))[0])
        accepted = (await self.command(self.b, attempt, 'answer', accepted=True, recoverable=True))[1]['call']
        self.assertEqual('accepted', accepted['phase'])
        self.assertNotIn('launch', accepted)
        caller = (await self.command(self.a, attempt, 'status'))[1]['call']
        repeated_ring = (await self.command(self.a, attempt, 'ring', kind='video'))[1]['call']
        self.assertEqual((caller['launch']['id'], caller['launch']['ticket']['token']),
                         (repeated_ring['launch']['id'], repeated_ring['launch']['ticket']['token']))
        callee = (await self.command(self.b, attempt, 'answer', accepted=True, recoverable=True))[1]['call']
        self.assertEqual('attaching', caller['phase'])
        self.assertEqual(409, (await self.command(self.a, attempt, 'progress', stage='attached'))[0])
        self.assertEqual(403, (await self.command(self.stranger, attempt, 'status'))[0])
        tickets = [caller['launch']['ticket'], callee['launch']['ticket']]
        sockets = [await self.attach(ticket, attempt) for ticket in tickets]
        for stage in ('verified', 'connected'):
            for device in (self.a, self.b):
                self.assertEqual(200, (await self.command(device, attempt, 'progress', stage=stage))[0])
        self.assertEqual('connected', (await self.command(self.b, attempt, 'status'))[1]['call']['phase'])
        for socket in sockets:
            await socket.close()
        await self.client.close()
        await self.start_server()
        self.assertEqual('connected', (await self.command(self.a, attempt, 'status'))[1]['call']['phase'])
        restored = await self.attach(tickets[1], attempt)
        ended = (await self.command(self.a, attempt, 'end'))[1]['call']
        self.assertEqual('ended', ended['phase'])
        self.assertEqual('ended', (await self.command(self.b, attempt, 'answer', accepted=True))[1]['call']['phase'])
        async with asyncio.timeout(3):
            while (await restored.receive()).type == WSMsgType.TEXT:
                pass
        await restored.close()

    async def test_cancel_before_ring_and_stale_cancel_after_redial(self):
        await self.pair()
        first, second = secrets.token_hex(8), secrets.token_hex(8)
        reply = (await self.command(self.a, first, 'cancel', kind='audio'))[1]['call']
        self.assertEqual('cancelled', reply['outcome'])
        self.assertEqual('cancelled', (await self.command(self.a, first, 'ring', kind='audio'))[1]['call']['outcome'])
        self.assertEqual(second, (await self.command(self.a, second, 'ring', kind='audio'))[1]['ring']['id'])
        self.assertEqual(second, (await self.command(self.a, second, 'ring', kind='audio'))[1]['ring']['id'])
        await self.command(self.a, first, 'cancel')
        self.assertEqual(second, (await self.command(self.b, second, 'status'))[1]['ring']['id'])

    async def test_legacy_answer_does_not_report_a_failed_call_to_recoverable_caller(self):
        await self.pair()
        caller, receiver = await self.socket(self.a), await self.socket(self.b)
        attempt = secrets.token_hex(8)
        self.assertEqual(200, (await self.command(self.a, attempt, 'ring', kind='audio'))[0])
        await self.event(receiver, 'pairState', lambda state: (state.get('ring') or {}).get('id') == attempt)
        await receiver.send_json(dict(type='answer', id=attempt, accepted=True))
        launch = await self.event(caller, 'pairLaunch')
        self.assertEqual(attempt, launch['id'])
        status, result = await self.command(self.a, attempt, 'status')
        self.assertEqual(200, status)
        self.assertIsNone(result['call'])
        self.assertEqual(launch, result['legacyLaunch'])
        retry_status, retry_outcome = await self.command(self.a, attempt, 'ring', kind='audio')
        self.assertEqual((200, launch), (retry_status, retry_outcome['legacyLaunch']))
        self.assertNotIn('legacyLaunch', (await self.command(self.a, secrets.token_hex(8), 'status'))[1])
        self.assertEqual(403, (await self.command(self.stranger, attempt, 'status'))[0])
        await caller.close()
        await receiver.close()

    async def test_recoverable_answer_gets_exact_legacy_video_launch_in_http_reply(self):
        await self.pair()
        caller, receiver = await self.socket(self.a), await self.socket(self.b)
        attempt = secrets.token_hex(8)
        await caller.send_json(dict(type='ring', id=attempt, kind='video_silent'))
        await self.event(receiver, 'pairState', lambda state: (state.get('ring') or {}).get('id') == attempt)
        status, result = await self.command(self.b, attempt, 'answer', accepted=True, recoverable=True)
        self.assertEqual(200, status)
        self.assertIsNone(result['call'])
        launch = result['legacyLaunch']
        self.assertEqual((attempt, 'video', True), (launch['id'], launch['kind'], launch['incoming']))
        retry_status, retry_outcome = await self.command(self.b, attempt, 'answer', accepted=True, recoverable=True)
        self.assertEqual((200, launch), (retry_status, retry_outcome['legacyLaunch']))
        caller_launch = await self.event(caller, 'pairLaunch')
        self.assertEqual(attempt, caller_launch['id'])
        self.assertNotEqual(launch['ticket']['token'], caller_launch['ticket']['token'])
        await caller.close()
        await receiver.close()

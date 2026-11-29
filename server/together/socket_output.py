"""One bounded writer per socket, with reserved capacity for call control."""
import asyncio
from collections import deque
import json
import logging


CRITICAL = frozenset({
    'signal', 'pong', 'roomAttached', 'pairLaunch', 'callTerminal', 'ringResult', 'pairState', 'error',
})
REPLACEABLE = frozenset({'state', 'network', 'gameAim', 'chatTyping'})


class SocketOutput:
    def __init__(self, socket):
        self.socket = socket
        self.urgent = deque()
        self.normal = deque()
        self.ready = asyncio.Event()
        self.failed = False
        self.writer = asyncio.create_task(self.write())

    @property
    def closed(self):
        return self.failed or self.socket.closed

    async def send_json(self, payload):
        if self.closed:
            raise ConnectionError('WebSocket is closed')
        kind = payload.get('type')
        urgent = kind in CRITICAL
        queue, count, budget = (self.urgent, 96, 1_048_576) if urgent else (self.normal, 64, 524_288)
        encoded = json.dumps(payload, separators=(',', ':'))

        def full():
            return len(queue) >= count or len(encoded) + sum(len(item) for _, item in queue) > budget

        if kind in REPLACEABLE and full():
            if kind == 'state':
                self.normal = queue = deque((key, item) for key, item in queue if key != kind)
            else:
                return
        if full():
            self.failed = True
            self.ready.set()
            logging.info('Together signaling output exceeded its queue limit')
            raise ConnectionError('WebSocket output is full')
        queue.append((kind, encoded))
        self.ready.set()

    async def write(self):
        try:
            while not self.closed:
                await self.ready.wait()
                while (self.urgent or self.normal) and not self.closed:
                    _, payload = (self.urgent or self.normal).popleft()
                    async with asyncio.timeout(2):
                        await self.socket.send_str(payload)
                self.ready.clear()
        except (OSError, RuntimeError, asyncio.TimeoutError) as error:
            self.failed = True
            logging.info('Together signaling write interrupted: %s', type(error).__name__)
        finally:
            if self.failed and not self.socket.closed:
                await self.socket.close(code=1013, message=b'Reconnect signaling')

    async def close(self, **kwargs):
        if self.writer is not asyncio.current_task():
            self.writer.cancel()
        try:
            async with asyncio.timeout(1):
                await self.socket.close(**kwargs)
        except asyncio.TimeoutError:
            pass

    async def stop(self):
        self.writer.cancel()
        await asyncio.gather(self.writer, return_exceptions=True)

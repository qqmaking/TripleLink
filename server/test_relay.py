import asyncio
import base64
import os
import struct
import unittest
import uuid
from triplelink import Relay, CLIENT, frame, valid_packet

SECRET = b'local-test-only-token-123456789'
OTHER = bytes([203, 0, 113, 10])

def packet(src, dst):
    return b'\x45\x00\x00\x14' + b'\x00'*8 + src + dst

class RelayTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.r, self.w = os.pipe()
        os.set_blocking(self.r, False)
        self.relay = Relay(self.w, SECRET)
        self.server = await asyncio.start_server(self.relay.handle, '127.0.0.1', 0, limit=2048)
        self.port = self.server.sockets[0].getsockname()[1]
        self.session = str(uuid.uuid4()).encode()
        self.clients = []

    async def asyncTearDown(self):
        for w in self.clients:
            w.close()
            await w.wait_closed()
        await asyncio.sleep(.05)
        self.server.close()
        await self.server.wait_closed()
        os.close(self.r)
        os.close(self.w)

    async def connect(self, secret=SECRET, session=None):
        r, w = await asyncio.open_connection('127.0.0.1', self.port)
        self.clients.append(w)
        w.write(b'TL1 ' + (session or self.session) + b' ' + base64.b64encode(secret) + b'\n')
        await w.drain()
        return r, w, await asyncio.wait_for(r.readexactly(1), 2)

    async def test_three_paths_and_packets(self):
        paths = [await self.connect() for _ in range(3)]
        self.assertTrue(all(p[2] == b'\x01' for p in paths))
        self.assertEqual((await self.connect())[2], b'\x00')
        upload = packet(CLIENT, OTHER)
        for _, w, _ in paths:
            w.write(frame(upload))
            await w.drain()
        await asyncio.sleep(.05)
        self.assertEqual(os.read(self.r, 4096), upload * 3)
        download = packet(OTHER, CLIENT)
        for _ in paths:
            self.assertTrue(self.relay.downlink(download))
        for r, _, _ in paths:
            size = struct.unpack('!H', await asyncio.wait_for(r.readexactly(2), 2))[0]
            self.assertEqual(await r.readexactly(size), download)

    async def test_auth_and_wrong_session(self):
        self.assertEqual((await self.connect(b'invalid'))[2], b'\x00')
        self.assertEqual((await self.connect())[2], b'\x01')
        self.assertEqual((await self.connect(session=str(uuid.uuid4()).encode()))[2], b'\x00')

    async def test_packet_validation(self):
        self.assertTrue(valid_packet(packet(CLIENT, OTHER), True))
        self.assertFalse(valid_packet(packet(OTHER, CLIENT), True))
        self.assertFalse(valid_packet(b'\x45', True))
        self.assertFalse(self.relay.uplink(packet(OTHER, CLIENT)))
        with self.assertRaises(ValueError): frame(b'x'*1281)

if __name__ == '__main__':
    unittest.main()

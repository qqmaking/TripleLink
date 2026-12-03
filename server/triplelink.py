#!/usr/bin/env python3
"""Single-user IPv4 TLS multipath TUN relay; experimental, not a production VPN."""
import argparse
import asyncio
import base64
import fcntl
import hmac
import ipaddress
import os
import ssl
import struct
import uuid

MTU = 1280
CLIENT = ipaddress.IPv4Address('10.231.0.2').packed

def frame(data):
    if len(data) > MTU:
        raise ValueError('oversized frame')
    return struct.pack('!H', len(data)) + data

def valid_packet(data, from_client):
    if not 20 <= len(data) <= MTU or data[0] >> 4 != 4:
        return False
    ihl = (data[0] & 15) * 4
    if not 20 <= ihl <= len(data) or int.from_bytes(data[2:4], 'big') != len(data):
        return False
    return (data[12:16] if from_client else data[16:20]) == CLIENT

class Relay:
    def __init__(self, tun, secret):
        self.tun = tun
        self.secret = secret
        self.session = None
        self.paths = {}
        self.cursor = 0

    def downlink(self, packet):
        if not valid_packet(packet, False) or not self.paths:
            return False
        queues = list(self.paths.values())
        start = self.cursor % len(queues)
        self.cursor += 1
        for i in range(len(queues)):
            q = queues[(start + i) % len(queues)]
            if not q.full():
                q.put_nowait(packet)
                return True
        return False

    def tun_read(self):
        try:
            data = os.read(self.tun, MTU + 1)
            if data:
                self.downlink(data)
        except BlockingIOError:
            pass

    def uplink(self, packet):
        if not valid_packet(packet, True):
            return False
        try:
            return os.write(self.tun, packet) == len(packet)
        except BlockingIOError:
            return False

    async def writer(self, writer, queue):
        while True:
            try:
                data = await asyncio.wait_for(queue.get(), 5)
            except asyncio.TimeoutError:
                data = b''
            writer.write(frame(data))
            await asyncio.wait_for(writer.drain(), 10)

    async def handle(self, reader, writer):
        path = object()
        task = None
        try:
            hello = await asyncio.wait_for(reader.readline(), 8)
            if len(hello) > 1024:
                return
            parts = hello.strip().split(b' ')
            if len(parts) != 3 or parts[0] != b'TL1':
                return
            session = str(uuid.UUID(parts[1].decode('ascii')))
            secret = base64.b64decode(parts[2], validate=True)
            if not hmac.compare_digest(secret, self.secret):
                writer.write(b'\x00')
                await writer.drain()
                return
            if self.paths and self.session != session or len(self.paths) >= 3:
                writer.write(b'\x00')
                await writer.drain()
                return
            self.session = session
            queue = asyncio.Queue(maxsize=128)
            self.paths[path] = queue
            writer.write(b'\x01')
            await writer.drain()
            task = asyncio.create_task(self.writer(writer, queue))
            task.add_done_callback(lambda _: writer.close())
            while True:
                n = struct.unpack('!H', await asyncio.wait_for(reader.readexactly(2), 25))[0]
                if n == 0:
                    continue
                if not 20 <= n <= MTU:
                    break
                packet = await asyncio.wait_for(reader.readexactly(n), 10)
                self.uplink(packet)
        except (OSError, ValueError, asyncio.TimeoutError, asyncio.IncompleteReadError):
            pass
        finally:
            self.paths.pop(path, None)
            if not self.paths:
                self.session = None
            if task is not None:
                task.cancel()
                await asyncio.gather(task, return_exceptions=True)
            writer.close()
            try:
                await asyncio.wait_for(writer.wait_closed(), 3)
            except (OSError, asyncio.TimeoutError):
                pass

async def main(args):
    secret = os.environ.get('TRIPLELINK_TOKEN', '').encode()
    if not 24 <= len(secret) <= 512:
        raise SystemExit('TRIPLELINK_TOKEN must contain 24-512 bytes')
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(args.cert, args.key)
    fd = os.open('/dev/net/tun', os.O_RDWR | os.O_NONBLOCK)
    try:
        fcntl.ioctl(fd, 0x400454ca, struct.pack('16sH', args.tun.encode(), 0x0001 | 0x1000))
        relay = Relay(fd, secret)
        loop = asyncio.get_running_loop()
        loop.add_reader(fd, relay.tun_read)
        server = await asyncio.start_server(relay.handle, args.listen, args.port, ssl=ctx, ssl_handshake_timeout=8, limit=2048)
        print(f'TripleLink listening on {args.listen}:{args.port}', flush=True)
        async with server:
            await server.serve_forever()
    finally:
        os.close(fd)

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--listen', default='0.0.0.0')
    p.add_argument('--port', type=int, default=4433)
    p.add_argument('--cert', required=True)
    p.add_argument('--key', required=True)
    p.add_argument('--tun', default='tlbond0')
    asyncio.run(main(p.parse_args()))

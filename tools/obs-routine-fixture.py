"""Loopback OBS WebSocket fixture for the isolated Android OBS routine probe."""

import argparse
import base64
import hashlib
import json
import socket
import struct
import time
from pathlib import Path

def b64_hash(value):
    return base64.b64encode(hashlib.sha256(value.encode()).digest()).decode()

def packet(stream, opcode, data):
    if opcode == 1:
        data = json.dumps(data, separators=(',', ':')).encode()
    length = bytes([len(data)]) if len(data) < 126 else b'\x7e' + struct.pack('!H', len(data))
    stream.write(bytes([0x80 | opcode]) + length + data)
    stream.flush()

def receive(stream):
    first = stream.read(2)
    if len(first) != 2:
        raise EOFError
    opcode, length = first[0] & 15, first[1] & 127
    assert first[1] & 128
    if length == 126:
        length = struct.unpack('!H', stream.read(2))[0]
    mask = stream.read(4)
    data = bytes(x ^ mask[i % 4] for i, x in enumerate(stream.read(length)))
    if opcode == 8:
        raise EOFError
    assert opcode == 1
    return json.loads(data)

def handle(sock, scenario):
    with sock.makefile('rwb') as stream:
        assert stream.readline().startswith(b'GET / HTTP/1.1')
        headers = {}
        for line in iter(stream.readline, b'\r\n'):
            if not line:
                raise EOFError
            k, v = line.decode().split(':', 1)
            headers[k.lower()] = v.strip()
        key = (headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode()
        accept = base64.b64encode(hashlib.sha1(key).digest()).decode()
        stream.write(('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n'
                      f'Sec-WebSocket-Accept: {accept}\r\nSec-WebSocket-Protocol: obswebsocket.json\r\n\r\n').encode())
        stream.flush()
        salt, challenge = f'fixture-salt-{scenario}', f'fixture-challenge-{scenario}'
        packet(stream, 1, {'op': 0, 'd': {'rpcVersion': 1, 'authentication': {'salt': salt, 'challenge': challenge}}})
        identify = receive(stream)
        assert identify['op'] == 1 and identify['d']['authentication'] == b64_hash(b64_hash('local-obs-fixture' + salt) + challenge)
        packet(stream, 1, {'op': 2, 'd': {'negotiatedRpcVersion': 1}})
        print(f'{scenario} AUTHENTICATED', flush=True)
        requests = []
        while True:
            try:
                request = receive(stream)
            except EOFError:
                break
            assert request['op'] == 6
            d = request['d']
            kind = d['requestType']
            requests.append(kind)
            print(f'{scenario} {kind}', flush=True)
            if kind == 'StopRecord':
                packet(stream, 8, struct.pack('!H', 1000))
                break
            result = {}
            if kind == 'GetRecordStatus':
                if scenario == 5:
                    active = len(requests) >= 3
                else:
                    active = scenario > 1 or len(requests) >= 4
                if scenario == 1 and len(requests) == 4:
                    time.sleep(0.45)
                result['outputActive'] = active
                print(f'{scenario} outputActive={active}', flush=True)
            packet(stream, 1, {'op': 7, 'd': {'requestType': kind, 'requestId': d['requestId'],
                   'requestStatus': {'result': True, 'code': 100}, 'responseData': result}})
        if scenario == 1:
            expected = ['GetRecordStatus', 'StartRecord', 'GetRecordStatus', 'GetRecordStatus']
        elif scenario == 2:
            expected = ['GetRecordStatus']
        elif scenario == 5:
            expected = ['GetRecordStatus', 'StartRecord', 'GetRecordStatus']
        else:
            expected = ['GetRecordStatus', 'StopRecord']
        assert requests == expected, requests

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('port_file', type=Path)
args = parser.parse_args()

with socket.socket() as server:
    server.bind(('127.0.0.1', 0))
    server.listen()
    server.settimeout(90)
    args.port_file.write_text(str(server.getsockname()[1]))
    for scenario in range(1, 6):
        conn, _ = server.accept()
        with conn:
            conn.settimeout(8)
            handle(conn, scenario)
    print('FIVE EXCHANGES VERIFIED', flush=True)

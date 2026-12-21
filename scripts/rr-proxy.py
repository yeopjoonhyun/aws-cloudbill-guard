"""실습용 분배기: 127.0.0.1:<listen>로 들어온 TCP 연결을 대상 포트들에 번갈아 넘긴다.
port-forward는 Pod 하나에만 연결되므로, Service의 부하 분산을 로컬에서 흉내 내려고 쓴다.
사용: python3 scripts/rr-proxy.py 18080 18091 18092
"""
import asyncio
import itertools
import sys


async def pipe(reader, writer):
    try:
        while data := await reader.read(65536):
            writer.write(data)
            await writer.drain()
    except ConnectionError:
        pass
    finally:
        writer.close()


async def main(listen, targets):
    turn = itertools.cycle(targets)

    async def handle(client_reader, client_writer):
        port = next(turn)
        print(f"연결 → {port}", flush=True)
        try:
            upstream_reader, upstream_writer = await asyncio.open_connection("127.0.0.1", port)
        except OSError:
            client_writer.close()
            return
        await asyncio.gather(pipe(client_reader, upstream_writer), pipe(upstream_reader, client_writer))

    server = await asyncio.start_server(handle, "127.0.0.1", listen)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main(int(sys.argv[1]), [int(p) for p in sys.argv[2:]]))

"""A slow, unreliable network for tests: relays the recorder's port with added delay, limited speed and cuts.

  python tools/slow_relay.py <recorder address>
  adb reverse tcp:18000 tcp:18000 ; adb reverse tcp:18001 tcp:18001
Control (port 18001), one line each:  set <delay ms each way> <kbit/s, 0 = no limit>  |  cut <ms>  |  bytes
It listens on this computer only, forwards bytes unread and logs nothing.
"""
import asyncio, sys, time

HOST, PORT = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 8000
S = dict(delay=0.0, rate=0, cut=0.0, down=0, next=0.0)      # next: when the shared downlink is free again

async def pipe(r, w, down):
    q = asyncio.Queue(64)
    async def read():
        while True:
            try: d = await r.read(8192)
            except OSError: d = b""
            now = time.monotonic(); at = now + S["delay"]
            if down and S["rate"] and d:
                S["next"] = max(S["next"], now) + len(d) * 8 / (S["rate"] * 1000)
                at += S["next"] - now
                if S["next"] - now > 0.25: await asyncio.sleep(S["next"] - now - 0.25)      # a router's small buffer
            await q.put((at, d))
            if not d: return
    async def write():
        while True:
            at, d = await q.get()
            at = max(at, S["cut"]); n = time.monotonic()
            if at > n: await asyncio.sleep(at - n)
            while S["cut"] > time.monotonic(): await asyncio.sleep(0.05)
            if not d: break
            w.write(d); await w.drain()
            if down: S["down"] += len(d)
    t = asyncio.create_task(read())
    try: await write()
    except OSError: pass
    t.cancel(); w.close()

async def relay(r, w):
    try: r2, w2 = await asyncio.open_connection(HOST, PORT)
    except OSError: w.close(); return
    await asyncio.sleep(S["delay"] * 2)                          # the connection handshake
    await asyncio.gather(pipe(r, w2, False), pipe(r2, w, True))

async def control(r, w):
    p = (await r.readline()).decode().split()
    if p[0] == "set": S["delay"] = int(p[1]) / 1000; S["rate"] = int(p[2]); S["next"] = 0
    if p[0] == "cut": S["cut"] = time.monotonic() + int(p[1]) / 1000
    w.write(f"{S['down']}\n".encode()); await w.drain(); w.close()

async def main():
    a = await asyncio.start_server(relay, "127.0.0.1", 18000); b = await asyncio.start_server(control, "127.0.0.1", 18001)
    await asyncio.gather(a.serve_forever(), b.serve_forever())
asyncio.run(main())

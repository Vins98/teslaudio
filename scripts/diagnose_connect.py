#!/usr/bin/env python3
"""Read-only network diagnostics for Spotify Soloist on Android / Debian proot.

Does not rely on /proc/net (unreadable on Android 10+).
Actively tests a bounded set of loopback TCP ports and mDNS UDP reception.
Does not read or print Spotify credentials or session data.
"""
import asyncio
import json
import os
from pathlib import Path
import socket
import urllib.error
import urllib.request

DATA_DIR = Path("/root/.local/share/soloist")
CONNECT_TIMEOUT = 0.13
CONCURRENCY = 180

def pid_info():
    path = DATA_DIR / "soloist.pid"
    try:
        return int(path.read_text().strip())
    except (OSError, ValueError):
        return None

def runtime_ws():
    result = {}
    for name in ("ws.addr", "ws.port"):
        try:
            result[name] = (DATA_DIR / name).read_text().strip()
        except OSError:
            result[name] = None
    return result

async def scan_loopback():
    sem = asyncio.Semaphore(CONCURRENCY)
    found = []
    async def probe(port):
        async with sem:
            try:
                reader, writer = await asyncio.wait_for(
                    asyncio.open_connection("127.0.0.1", port), timeout=CONNECT_TIMEOUT)
                found.append(port)
                writer.close()
                await writer.wait_closed()
            except (OSError, asyncio.TimeoutError):
                return
    await asyncio.gather(*(probe(port) for port in range(1, 65536)))
    return sorted(found)

def zeroconf_probe(port, path):
    for hostname in ("127.0.0.1",):
        try:
            url = "http://%s:%d/%s?action=getInfo" % (hostname, port, path.lstrip("/"))
            req = urllib.request.Request(url, headers={"User-Agent": "Teslaudio-Diagnostics/2"})
            with urllib.request.urlopen(req, timeout=0.6) as response:
                if int(response.status) != 200:
                    continue
                payload = response.read(16384)
                obj = json.loads(payload)
                if isinstance(obj, dict) and (
                    obj.get("brandDisplayName") == "Soloist" or
                    (obj.get("deviceID") and ("publicKey" in obj or "remoteName" in obj))
                ):
                    return {"port": port, "path": path, "remoteName": obj.get("remoteName"), "brandDisplayName": obj.get("brandDisplayName"),
                            "status": obj.get("status"), "response_keys": sorted(obj.keys())}
        except (OSError, ValueError, urllib.error.HTTPError, json.JSONDecodeError):
            continue
    return None

def multicast_probe():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind(("0.0.0.0", 0))
        destination=("224.0.0.251", 5353)
        query=(b"\x00\x00\x00\x00\x00\x01\x00\x00\x00\x00\x00\x00"
               b"\x10_spotify-connect\x04_tcp\x05local\x00\x00\x0c\x00\x01")
        sock.sendto(query, destination)
        return "mDNS multicast query sent on default route (no response guarantee)"
    except OSError as exc:
        return "mDNS multicast send failed: %s: %s" % (type(exc).__name__,exc)
    finally:
        sock.close()

def main():
    print("=== Teslaudio / Spotify Connect discovery (READ ONLY, v2) ===")
    pid=pid_info()
    print("Soloist PID file:", pid or "missing")
    print("WebSocket runtime metadata:", json.dumps(runtime_ws()))
    print("Network interfaces:", ", ".join(name for _,name in socket.if_nameindex()))
    try:
        Path("/proc/net/tcp").read_text()
        print("/proc/net visibility: accessible")
    except OSError as exc:
        print("/proc/net visibility: unavailable (%s) — earlier empty socket lists were inconclusive" % type(exc).__name__)
    print("Scanning 127.0.0.1 TCP ports (no root, no /proc/net)...", flush=True)
    ports=asyncio.run(scan_loopback())
    print("Reachable TCP loopback ports (%d): %s" % (len(ports), ", ".join(map(str,ports[:100])) or "none"))
    print("Spotify ZeroConf HTTP probes (only local, GET getInfo):")
    candidates = []
    # The ZeroConf path is advertised by CPath; when mDNS is unavailable it is
    # impossible to know the custom path. Test common documented paths only.
    for port in ports:
        if port in (8080,9090):
            continue
        for path in ("zc", "", "spotifyConnect", "zeroconf"):
            found=zeroconf_probe(port,path)
            if found:
                candidates.append(found)
                break
    if candidates:
        for record in candidates:
            print("  FOUND: port=%s path=/%s remoteName=%r brand=%r status=%r keys=%s" %
                  (record["port"],record["path"],record["remoteName"],record["brandDisplayName"],record["status"],
                   ",".join(record["response_keys"])))
    else:
        print("  No validated endpoint with common paths; a custom CPath may still exist.")
    print(multicast_probe())
    print("NOTE: port 9090 is Soloist's WebSocket API, NOT its ZeroConf HTTP endpoint.")
    print("NOTE: loopback scanning cannot prove reachability from the hotspot client.")
    print("NOTE: no keys, credentials, or device authentication state are changed.")

if __name__=="__main__":
    main()

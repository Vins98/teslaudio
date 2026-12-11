#!/usr/bin/env python3
"""Read-only Spotify Connect / Soloist networking diagnostics, Linux/proot."""
import json
import os
from pathlib import Path
import socket
import struct
import urllib.request

def socket_rows(protocol):
    path = Path("/proc/net/" + protocol)
    result = []
    try:
        for row in path.read_text().splitlines()[1:]:
            p = row.split()
            if len(p) < 10:
                continue
            addr, port_hex = p[1].split(":")
            port = int(port_hex, 16)
            ip = socket.inet_ntoa(bytes.fromhex(addr)[::-1])
            state = p[3]
            if protocol == "tcp" and state != "0A":
                continue
            result.append({"ip": ip, "port": port, "inode": p[9]})
    except (OSError, ValueError):
        pass
    return result

def soloist_pid():
    path = Path("/root/.local/share/soloist/soloist.pid")
    if path.exists():
        try:
            return int(path.read_text().strip())
        except (ValueError, OSError):
            pass
    return None

def soloist_inodes(pid):
    if not pid:
        return set()
    inodes = set()
    try:
        for fd in (Path("/proc") / str(pid) / "fd").iterdir():
            try:
                target = os.readlink(fd)
                if target.startswith("socket:[") and target.endswith("]"):
                    inodes.add(target[8:-1])
            except OSError:
                continue
    except OSError:
        pass
    return inodes

def inspect_http(ip, port):
    # Loopback only. These requests do not authenticate or modify Soloist state.
    if port in (8080, 9090):
        return None
    addr = ip if ip not in ("0.0.0.0", "127.0.0.1") else "127.0.0.1"
    try:
        request = urllib.request.Request(
            "http://%s:%d/?action=getInfo" % (addr, port),
            headers={"User-Agent": "Teslaudio-Local-Diagnostics/1"})
        with urllib.request.urlopen(request, timeout=0.4) as response:
            payload = response.read(5000).decode("utf-8", errors="replace")
            data = json.loads(payload)
            if isinstance(data, dict) and any(k in data for k in ("deviceID", "remoteName", "status", "publicKey")):
                return {"port": port, "response_status": response.status,
                        "keys": sorted(data.keys()), "remoteName": data.get("remoteName"),
                        "status": data.get("status")}
    except Exception:
        return None
    return None

def main():
    pid = soloist_pid()
    inodes = soloist_inodes(pid)
    tcp = socket_rows("tcp")
    udp = socket_rows("udp")
    print("=== Teslaudio / Spotify Connect discovery (READ ONLY) ===")
    print("Soloist PID:", pid or "not found")
    print("Soloist socket ownership readable:", bool(inodes))
    print("Interfaces:", ", ".join("%s(%s)" % (n, i) for i, n in socket.if_nameindex()))
    print("TCP listening ports (ip:port; * = Soloist):")
    for item in tcp:
        print("  %s:%d%s" % (item["ip"], item["port"], " *" if item["inode"] in inodes else ""))
    print("UDP 5353 / mDNS sockets:")
    mdns = [x for x in udp if x["port"] == 5353]
    for item in mdns:
        print("  %s:%d%s" % (item["ip"], item["port"], " *" if item["inode"] in inodes else ""))
    if not mdns:
        print("  none visible (does not prove mDNS is disabled)")
    print("Possible Spotify ZeroConf HTTP endpoints:")
    candidates = [x for x in tcp if x["inode"] in inodes] if inodes else tcp
    matches = [z for x in candidates[:80] if (z := inspect_http(x["ip"], x["port"]))]
    if matches:
        for item in matches:
            print("  port=%s remoteName=%r status=%r keys=%s" %
                  (item["port"], item["remoteName"], item["status"], ",".join(item["keys"])))
    else:
        print("  no ZeroConf getInfo response detected (may use another interface/path)")
    print("NOTE: WebSocket 9090 is NOT the Spotify Connect HTTP ZeroConf port.")
    print("NOTE: This script does not reveal account tokens or change Soloist settings.")

if __name__ == "__main__":
    main()

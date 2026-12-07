import * as dgram from 'node:dgram';
import * as http from 'node:http';
import * as vscode from 'vscode';
import { DiscoveredWifiDevice } from '../types';

const MDNS_ADDR = '224.0.0.251';
const MDNS_PORT = 5353;
const SERVICE_QUERIES = ['_droidbridge._tcp.local', '_mcp._tcp.local'];
const SECRET_PREFIX = 'droidbridge.token.';

export class MdnsDiscovery implements vscode.Disposable {
  private readonly devices = new Map<string, DiscoveredWifiDevice>();
  private readonly _onDiscovered = new vscode.EventEmitter<DiscoveredWifiDevice[]>();
  readonly onDiscovered = this._onDiscovered.event;

  constructor(private readonly secrets: vscode.SecretStorage) {}

  async scanOnce(timeoutMs = 2200): Promise<DiscoveredWifiDevice[]> {
    return new Promise((resolve) => {
      const socket = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      const srvHosts = new Map<string, { target: string; port: number; serviceType: string }>();
      const aRecords = new Map<string, string>();

      const finish = () => {
        for (const [serviceName, srv] of srvHosts.entries()) {
          const ip = aRecords.get(srv.target) ?? srv.target;
          if (/^\d+\.\d+\.\d+\.\d+$/.test(ip)) {
            const isMcp = srv.serviceType.includes('_mcp.');
            const existing = this.devices.get(ip);
            const wsPort = isMcp ? (existing?.wsPort ?? 8765) : srv.port;
            const httpPort = isMcp ? srv.port : (existing?.httpPort ?? 8766);
            this.devices.set(ip, {
              id: `wifi:${ip}`,
              serviceName: serviceName.replace(/\._(droidbridge|mcp)\._tcp\.local\.?$/i, ''),
              host: ip,
              wsPort,
              httpPort,
              serviceType: srv.serviceType,
              discoveredAt: Date.now()
            });
          }
        }
        try {
          socket.close();
        } catch {
          // ignore
        }
        const list = Array.from(this.devices.values());
        this._onDiscovered.fire(list);
        resolve(list);
      };

      const timer = setTimeout(finish, timeoutMs);

      socket.on('error', () => {
        clearTimeout(timer);
        finish();
      });

      socket.on('message', (msg, rinfo) => {
        try {
          const parsed = parseMdnsPacket(msg);
          for (const rec of parsed) {
            if (rec.type === 'PTR' && rec.ptrName) {
              if (!srvHosts.has(rec.ptrName)) {
                srvHosts.set(rec.ptrName, { target: rinfo.address, port: 8765, serviceType: rec.name });
              }
            } else if (rec.type === 'SRV' && rec.srvTarget && rec.port) {
              srvHosts.set(rec.name, { target: rec.srvTarget, port: rec.port, serviceType: rec.name });
            } else if (rec.type === 'A' && rec.ip) {
              aRecords.set(rec.name, rec.ip);
            }
          }
        } catch {
          // ignore malformed mDNS packet
        }
      });

      socket.bind(0, () => {
        for (const svc of SERVICE_QUERIES) {
          const query = buildMdnsPtrQuery(svc);
          socket.send(query, MDNS_PORT, MDNS_ADDR);
        }
      });
    });
  }

  async pairWithCode(
    host: string,
    httpPort: number,
    code: string,
    ideName = 'VS Code (DroidBridge)'
  ): Promise<{ ok: boolean; token?: string; error?: string }> {
    const cleanCode = code.replace(/[^0-9]/g, '');
    const payload = JSON.stringify({
      code: cleanCode,
      ide_name: ideName,
      ide_type: 'VSCODE'
    });

    return new Promise((resolve) => {
      const req = http.request(
        {
          host,
          port: httpPort,
          path: '/api/pair',
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'Content-Length': Buffer.byteLength(payload)
          },
          timeout: 6000
        },
        (res) => {
          const chunks: Buffer[] = [];
          res.on('data', (c: Buffer) => chunks.push(c));
          res.on('end', async () => {
            try {
              const json = JSON.parse(Buffer.concat(chunks).toString('utf8')) as {
                ok?: boolean;
                token?: string;
                error?: string;
              };
              if (json.ok && json.token) {
                await this.saveToken(host, json.token);
                resolve({ ok: true, token: json.token });
              } else {
                resolve({ ok: false, error: json.error || `HTTP ${res.statusCode}` });
              }
            } catch {
              resolve({ ok: false, error: 'Invalid response from device' });
            }
          });
        }
      );
      req.on('error', (err) => resolve({ ok: false, error: err.message }));
      req.on('timeout', () => {
        req.destroy();
        resolve({ ok: false, error: 'Pairing timed out' });
      });
      req.write(payload);
      req.end();
    });
  }

  async getSavedToken(host: string): Promise<string | undefined> {
    return this.secrets.get(`${SECRET_PREFIX}${host}`);
  }

  async saveToken(host: string, token: string): Promise<void> {
    await this.secrets.store(`${SECRET_PREFIX}${host}`, token);
  }

  async clearToken(host: string): Promise<void> {
    await this.secrets.delete(`${SECRET_PREFIX}${host}`);
  }

  dispose(): void {
    this._onDiscovered.dispose();
  }
}

function buildMdnsPtrQuery(serviceName: string): Buffer {
  const labels = serviceName.replace(/\.$/, '').split('.');
  const nameParts: Buffer[] = [];
  for (const label of labels) {
    const b = Buffer.from(label, 'utf8');
    nameParts.push(Buffer.from([b.length]), b);
  }
  nameParts.push(Buffer.from([0]));

  const header = Buffer.from([
    0x00, 0x00, // ID
    0x00, 0x00, // Flags
    0x00, 0x01, // QDCOUNT = 1
    0x00, 0x00, // ANCOUNT
    0x00, 0x00, // NSCOUNT
    0x00, 0x00  // ARCOUNT
  ]);
  const questionFooter = Buffer.from([
    0x00, 0x0c, // QTYPE = PTR
    0x00, 0x01  // QCLASS = IN
  ]);
  return Buffer.concat([header, ...nameParts, questionFooter]);
}

interface ParsedDnsRecord {
  name: string;
  type: 'PTR' | 'SRV' | 'A' | 'OTHER';
  ptrName?: string;
  srvTarget?: string;
  port?: number;
  ip?: string;
}

function parseMdnsPacket(buf: Buffer): ParsedDnsRecord[] {
  if (buf.length < 12) return [];
  const qdCount = buf.readUInt16BE(4);
  const anCount = buf.readUInt16BE(6) + buf.readUInt16BE(8) + buf.readUInt16BE(10);
  let offset = 12;

  for (let i = 0; i < qdCount; i++) {
    const res = readDnsName(buf, offset);
    offset = res.nextOffset + 4;
    if (offset > buf.length) return [];
  }

  const records: ParsedDnsRecord[] = [];
  for (let i = 0; i < anCount && offset < buf.length; i++) {
    const nameRes = readDnsName(buf, offset);
    offset = nameRes.nextOffset;
    if (offset + 10 > buf.length) break;
    const rtype = buf.readUInt16BE(offset);
    const rdLength = buf.readUInt16BE(offset + 8);
    offset += 10;
    if (offset + rdLength > buf.length) break;
    const rdataStart = offset;

    if (rtype === 12) {
      const ptrRes = readDnsName(buf, rdataStart);
      records.push({ name: nameRes.name, type: 'PTR', ptrName: ptrRes.name });
    } else if (rtype === 33 && rdLength >= 6) {
      const port = buf.readUInt16BE(rdataStart + 4);
      const targetRes = readDnsName(buf, rdataStart + 6);
      records.push({ name: nameRes.name, type: 'SRV', port, srvTarget: targetRes.name });
    } else if (rtype === 1 && rdLength === 4) {
      const ip = `${buf[rdataStart]}.${buf[rdataStart + 1]}.${buf[rdataStart + 2]}.${buf[rdataStart + 3]}`;
      records.push({ name: nameRes.name, type: 'A', ip });
    }

    offset = rdataStart + rdLength;
  }
  return records;
}

function readDnsName(buf: Buffer, startOffset: number): { name: string; nextOffset: number } {
  const labels: string[] = [];
  let offset = startOffset;
  let jumped = false;
  let nextOffset = startOffset;
  let safety = 0;

  while (offset < buf.length && safety++ < 64) {
    const len = buf[offset];
    if (len === 0) {
      if (!jumped) nextOffset = offset + 1;
      break;
    }
    if ((len & 0xc0) === 0xc0) {
      if (offset + 1 >= buf.length) break;
      if (!jumped) nextOffset = offset + 2;
      jumped = true;
      offset = ((len & 0x3f) << 8) | buf[offset + 1];
      continue;
    }
    offset += 1;
    if (offset + len > buf.length) break;
    labels.push(buf.subarray(offset, offset + len).toString('utf8'));
    offset += len;
    if (!jumped) nextOffset = offset;
  }

  return { name: labels.join('.'), nextOffset };
}

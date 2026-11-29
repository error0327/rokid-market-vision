"""Serve the development backend over HTTPS on a private LAN."""
import argparse
from datetime import UTC, datetime, timedelta
from ipaddress import IPv4Address, IPv4Network
from pathlib import Path

import uvicorn
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID


PRIVATE_NETWORKS = tuple(map(IPv4Network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))


def certificates(address, directory):
    root = directory / str(address)
    root.mkdir(parents=True, exist_ok=True)
    ca, server, key_file = (root / name for name in ("ca.pem", "server.pem", "server-key.pem"))
    if all(path.is_file() for path in (ca, server, key_file)):
        return ca, server, key_file
    now = datetime.now(UTC)
    ca_key = ec.generate_private_key(ec.SECP256R1())
    server_key = ec.generate_private_key(ec.SECP256R1())
    ca_name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Market Vision local development CA")])
    server_name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, str(address))])

    def issue(subject, public_key):
        return (x509.CertificateBuilder().subject_name(subject).issuer_name(ca_name)
                .public_key(public_key).serial_number(x509.random_serial_number())
                .not_valid_before(now - timedelta(minutes=5)).not_valid_after(now + timedelta(days=365)))

    root_cert = (issue(ca_name, ca_key.public_key())
                 .add_extension(x509.BasicConstraints(ca=True, path_length=0), critical=True)
                 .add_extension(x509.SubjectKeyIdentifier.from_public_key(ca_key.public_key()), critical=False)
                 .add_extension(x509.KeyUsage(digital_signature=False, content_commitment=False,
                                               key_encipherment=False, data_encipherment=False,
                                               key_agreement=False, key_cert_sign=True, crl_sign=True,
                                               encipher_only=False, decipher_only=False), critical=True)
                 .sign(ca_key, hashes.SHA256()))
    server_cert = (issue(server_name, server_key.public_key())
                   .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
                   .add_extension(x509.AuthorityKeyIdentifier.from_issuer_public_key(ca_key.public_key()), critical=False)
                   .add_extension(x509.SubjectAlternativeName([x509.IPAddress(address)]), critical=False)
                   .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]), critical=False)
                   .sign(ca_key, hashes.SHA256()))
    ca.write_bytes(root_cert.public_bytes(serialization.Encoding.PEM))
    server.write_bytes(server_cert.public_bytes(serialization.Encoding.PEM))
    key_file.write_bytes(server_key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    return ca, server, key_file


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("host", type=IPv4Address)
    parser.add_argument("--port", type=int, default=8766)
    parser.add_argument("--directory", type=Path, default=Path("var/lan-https"))
    parser.add_argument("--prepare", action="store_true")
    args = parser.parse_args()
    if not any(args.host in network for network in PRIVATE_NETWORKS):
        parser.error("Use the computer's private LAN address")
    ca, server, key = certificates(args.host, args.directory)
    print(f"Debug CA: {ca}", flush=True)
    if not args.prepare:
        uvicorn.run("backend.main:app", host=str(args.host), port=args.port, ssl_certfile=str(server),
                    ssl_keyfile=str(key), access_log=False)


if __name__ == "__main__":
    main()

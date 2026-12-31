package org.openmemories.pmca.marketserver;

import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java TLS 1.0 / 1.1 / 1.2 server supporting TLS_RSA_WITH_AES_128_CBC_SHA and
 * TLS_RSA_WITH_AES_256_CBC_SHA. Designed so legacy Sony cameras (Android 2.3.7 OpenSSL)
 * can connect over USB-tunneled TLS on any modern Android version without Conscrypt TLS 1.0 blocks.
 */
public final class MiniTlsServer {
    public static final int VERSION_TLS_1_0 = 0x0301;
    public static final int VERSION_TLS_1_1 = 0x0302;
    public static final int VERSION_TLS_1_2 = 0x0303;

    public static final int CIPHER_RSA_AES_128_CBC_SHA = 0x002F;
    public static final int CIPHER_RSA_AES_256_CBC_SHA = 0x0035;

    private static final int CONTENT_CHANGE_CIPHER_SPEC = 20;
    private static final int CONTENT_ALERT = 21;
    private static final int CONTENT_HANDSHAKE = 22;
    private static final int CONTENT_APPLICATION_DATA = 23;

    private static final int HS_CLIENT_HELLO = 1;
    private static final int HS_SERVER_HELLO = 2;
    private static final int HS_CERTIFICATE = 11;
    private static final int HS_SERVER_HELLO_DONE = 14;
    private static final int HS_CLIENT_KEY_EXCHANGE = 16;
    private static final int HS_FINISHED = 20;

    public static final class ServerIdentity {
        public final PrivateKey privateKey;
        public final List<byte[]> certChainDer;

        public ServerIdentity(PrivateKey privateKey, List<byte[]> certChainDer) {
            this.privateKey = privateKey;
            this.certChainDer = certChainDer;
        }

        public static ServerIdentity fromPem(String pemText) throws Exception {
            PrivateKey key = null;
            List<byte[]> certs = new ArrayList<>();
            String[] lines = pemText.split("\\r?\\n");
            StringBuilder b64 = null;
            String blockType = null;
            CertificateFactory cf = CertificateFactory.getInstance("X.509");

            for (String line : lines) {
                String t = line.trim();
                if (t.startsWith("-----BEGIN ")) {
                    blockType = t.substring(11, t.length() - 5);
                    b64 = new StringBuilder();
                } else if (t.startsWith("-----END ") && b64 != null) {
                    byte[] der = Base64.getDecoder().decode(b64.toString());
                    if ("RSA PRIVATE KEY".equals(blockType)) {
                        key = parsePkcs1RsaPrivateKey(der);
                    } else if ("CERTIFICATE".equals(blockType)) {
                        Certificate c = cf.generateCertificate(new ByteArrayInputStream(der));
                        certs.add(c.getEncoded());
                    }
                    b64 = null;
                    blockType = null;
                } else if (b64 != null) {
                    b64.append(t);
                }
            }
            if (key == null || certs.isEmpty()) {
                throw new IllegalArgumentException("Invalid PEM identity (missing RSA key or certificates)");
            }
            return new ServerIdentity(key, certs);
        }

        private static PrivateKey parsePkcs1RsaPrivateKey(byte[] der) throws Exception {
            DerReader r = new DerReader(der);
            DerReader seq = r.readSequence();
            seq.readInteger(); // version
            BigInteger modulus = seq.readInteger();
            BigInteger publicExponent = seq.readInteger();
            BigInteger privateExponent = seq.readInteger();
            BigInteger prime1 = seq.readInteger();
            BigInteger prime2 = seq.readInteger();
            BigInteger exponent1 = seq.readInteger();
            BigInteger exponent2 = seq.readInteger();
            BigInteger coefficient = seq.readInteger();
            RSAPrivateCrtKeySpec spec = new RSAPrivateCrtKeySpec(
                    modulus, publicExponent, privateExponent, prime1, prime2, exponent1, exponent2, coefficient);
            return KeyFactory.getInstance("RSA").generatePrivate(spec);
        }
    }

    private static final class DerReader {
        final byte[] data;
        int pos;

        DerReader(byte[] data) {
            this(data, 0);
        }

        DerReader(byte[] data, int pos) {
            this.data = data;
            this.pos = pos;
        }

        int readLength() {
            int b = data[pos++] & 0xFF;
            if ((b & 0x80) == 0) return b;
            int n = b & 0x7F;
            int len = 0;
            for (int i = 0; i < n; i++) {
                len = (len << 8) | (data[pos++] & 0xFF);
            }
            return len;
        }

        DerReader readSequence() {
            int tag = data[pos++] & 0xFF;
            if (tag != 0x30) throw new IllegalArgumentException("Expected DER SEQUENCE");
            int len = readLength();
            byte[] inner = Arrays.copyOfRange(data, pos, pos + len);
            pos += len;
            return new DerReader(inner);
        }

        BigInteger readInteger() {
            int tag = data[pos++] & 0xFF;
            if (tag != 0x02) throw new IllegalArgumentException("Expected DER INTEGER");
            int len = readLength();
            byte[] bytes = Arrays.copyOfRange(data, pos, pos + len);
            pos += len;
            return new BigInteger(bytes);
        }
    }

    public interface ApplicationHandler {
        void onAppData(Session session, byte[] plaintext);
    }

    public static final class Session {
        private final ServerIdentity identity;
        private final ApplicationHandler appHandler;
        private final SecureRandom random = new SecureRandom();

        private final ByteArrayOutputStream inBuffer = new ByteArrayOutputStream();
        private final ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
        private final ByteArrayOutputStream handshakeBuf = new ByteArrayOutputStream();
        private final ByteArrayOutputStream transcript = new ByteArrayOutputStream();

        private int version = VERSION_TLS_1_0;
        private int cipherSuite = CIPHER_RSA_AES_128_CBC_SHA;
        private byte[] clientRandom;
        private byte[] serverRandom;
        private byte[] masterSecret;

        private byte[] clientMacKey;
        private byte[] serverMacKey;
        private byte[] clientEncKey;
        private byte[] serverEncKey;
        private byte[] clientIv;
        private byte[] serverIv;

        private long clientSeq = 0;
        private long serverSeq = 0;
        private boolean clientCipherActive = false;
        private boolean serverCipherActive = false;
        private boolean handshakeDone = false;
        private boolean closed = false;

        private enum State {
            WAIT_CLIENT_HELLO,
            WAIT_CLIENT_KEY_EXCHANGE,
            WAIT_CHANGE_CIPHER_SPEC,
            WAIT_CLIENT_FINISHED,
            CONNECTED
        }

        private State state = State.WAIT_CLIENT_HELLO;

        public Session(ServerIdentity identity, ApplicationHandler appHandler) {
            this.identity = identity;
            this.appHandler = appHandler;
        }

        public boolean isClosed() {
            return closed;
        }

        public void feedClientBytes(byte[] data) throws Exception {
            if (closed || data == null || data.length == 0) return;
            inBuffer.write(data);
            processRecords();
        }

        public byte[] drainServerBytes() {
            byte[] out = outBuffer.toByteArray();
            outBuffer.reset();
            return out;
        }

        public void sendAppData(byte[] plaintext) throws Exception {
            if (closed || !handshakeDone) {
                throw new IllegalStateException("TLS session not ready");
            }
            int off = 0;
            while (off < plaintext.length) {
                int len = Math.min(16384, plaintext.length - off);
                writeEncryptedRecord(CONTENT_APPLICATION_DATA, ByteUtil.slice(plaintext, off, off + len));
                off += len;
            }
        }

        public void close() {
            if (!closed) {
                try {
                    if (serverCipherActive) {
                        writeEncryptedRecord(CONTENT_ALERT, new byte[] { 1, 0 }); // warning, close_notify
                    }
                } catch (Exception ignored) {
                }
                closed = true;
            }
        }

        private void processRecords() throws Exception {
            byte[] buf = inBuffer.toByteArray();
            int pos = 0;
            while (pos < buf.length && !closed) {
                // Handle SSLv2-compatible ClientHello if first record in WAIT_CLIENT_HELLO
                if (state == State.WAIT_CLIENT_HELLO && (buf[pos] & 0x80) != 0 && pos + 2 <= buf.length) {
                    int len = ((buf[pos] & 0x7F) << 8) | (buf[pos + 1] & 0xFF);
                    if (pos + 2 + len > buf.length) break;
                    byte[] ssl2 = ByteUtil.slice(buf, pos + 2, pos + 2 + len);
                    pos += 2 + len;
                    handleSsl2ClientHello(ssl2);
                    continue;
                }

                if (pos + 5 > buf.length) break;
                int contentType = buf[pos] & 0xFF;
                int recLen = ByteUtil.u16be(buf, pos + 3);
                if (pos + 5 + recLen > buf.length) break;
                byte[] recPayload = ByteUtil.slice(buf, pos + 5, pos + 5 + recLen);
                pos += 5 + recLen;

                if (clientCipherActive) {
                    recPayload = decryptRecord(contentType, recPayload);
                }
                handlePlaintextRecord(contentType, recPayload);
            }

            inBuffer.reset();
            if (pos < buf.length) {
                inBuffer.write(buf, pos, buf.length - pos);
            }
        }

        private void handlePlaintextRecord(int contentType, byte[] payload) throws Exception {
            switch (contentType) {
                case CONTENT_HANDSHAKE:
                    handshakeBuf.write(payload);
                    processHandshakeMessages();
                    break;
                case CONTENT_CHANGE_CIPHER_SPEC:
                    if (state != State.WAIT_CHANGE_CIPHER_SPEC) {
                        throw new IllegalStateException("Unexpected ChangeCipherSpec");
                    }
                    clientCipherActive = true;
                    clientSeq = 0;
                    state = State.WAIT_CLIENT_FINISHED;
                    break;
                case CONTENT_ALERT:
                    if (payload.length >= 2 && (payload[1] & 0xFF) == 0) {
                        closed = true;
                    } else if (payload.length >= 2 && (payload[0] & 0xFF) == 2) {
                        throw new IOException("TLS fatal alert: " + (payload[1] & 0xFF));
                    }
                    break;
                case CONTENT_APPLICATION_DATA:
                    if (state != State.CONNECTED) {
                        throw new IllegalStateException("Application data before handshake complete");
                    }
                    appHandler.onAppData(this, payload);
                    break;
                default:
                    throw new IOException("Unknown TLS content type: " + contentType);
            }
        }

        private void processHandshakeMessages() throws Exception {
            byte[] buf = handshakeBuf.toByteArray();
            int pos = 0;
            while (pos + 4 <= buf.length) {
                int msgType = buf[pos] & 0xFF;
                int msgLen = ((buf[pos + 1] & 0xFF) << 16)
                        | ((buf[pos + 2] & 0xFF) << 8)
                        | (buf[pos + 3] & 0xFF);
                if (pos + 4 + msgLen > buf.length) break;
                byte[] fullMsg = ByteUtil.slice(buf, pos, pos + 4 + msgLen);
                byte[] body = ByteUtil.slice(buf, pos + 4, pos + 4 + msgLen);
                pos += 4 + msgLen;

                handleHandshakeMessage(msgType, fullMsg, body);
            }
            handshakeBuf.reset();
            if (pos < buf.length) {
                handshakeBuf.write(buf, pos, buf.length - pos);
            }
        }

        private void handleSsl2ClientHello(byte[] ssl2) throws Exception {
            if ((ssl2[0] & 0xFF) != 1) {
                throw new IOException("Unsupported SSLv2 message type");
            }
            int clientVer = ByteUtil.u16be(ssl2, 1);
            int cipherSpecLen = ByteUtil.u16be(ssl2, 3);
            int sessionIdLen = ByteUtil.u16be(ssl2, 5);
            int challengeLen = ByteUtil.u16be(ssl2, 7);
            int off = 9;

            List<Integer> suites = new ArrayList<>();
            for (int i = 0; i + 2 < cipherSpecLen; i += 3) {
                if ((ssl2[off + i] & 0xFF) == 0) {
                    suites.add(ByteUtil.u16be(ssl2, off + i + 1));
                }
            }
            off += cipherSpecLen + sessionIdLen;
            byte[] challenge = ByteUtil.slice(ssl2, off, off + challengeLen);
            byte[] crand = new byte[32];
            int copyLen = Math.min(32, challenge.length);
            System.arraycopy(challenge, challenge.length - copyLen, crand, 32 - copyLen, copyLen);

            transcript.write(ssl2);
            onClientHelloParsed(clientVer, crand, suites);
        }

        private void handleHandshakeMessage(int msgType, byte[] fullMsg, byte[] body) throws Exception {
            if (msgType == HS_CLIENT_HELLO && state == State.WAIT_CLIENT_HELLO) {
                transcript.write(fullMsg);
                int clientVer = ByteUtil.u16be(body, 0);
                byte[] crand = ByteUtil.slice(body, 2, 34);
                int pos = 34;
                int sidLen = body[pos++] & 0xFF;
                pos += sidLen;
                int csLen = ByteUtil.u16be(body, pos);
                pos += 2;
                List<Integer> suites = new ArrayList<>();
                for (int i = 0; i < csLen; i += 2) {
                    suites.add(ByteUtil.u16be(body, pos + i));
                }
                onClientHelloParsed(clientVer, crand, suites);
            } else if (msgType == HS_CLIENT_KEY_EXCHANGE && state == State.WAIT_CLIENT_KEY_EXCHANGE) {
                transcript.write(fullMsg);
                int encLen = ByteUtil.u16be(body, 0);
                byte[] encryptedPreMaster = ByteUtil.slice(body, 2, 2 + encLen);
                Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                rsa.init(Cipher.DECRYPT_MODE, identity.privateKey);
                byte[] preMaster = rsa.doFinal(encryptedPreMaster);
                deriveKeys(preMaster);
                state = State.WAIT_CHANGE_CIPHER_SPEC;
            } else if (msgType == HS_FINISHED && state == State.WAIT_CLIENT_FINISHED) {
                byte[] expected = computeVerifyData("client finished", transcript.toByteArray());
                if (!MessageDigest.isEqual(expected, body)) {
                    throw new IOException("Client Finished verify_data mismatch");
                }
                transcript.write(fullMsg);

                // Send Server ChangeCipherSpec + Server Finished
                writePlaintextRecord(CONTENT_CHANGE_CIPHER_SPEC, new byte[] { 1 });
                serverCipherActive = true;
                serverSeq = 0;

                byte[] serverVerify = computeVerifyData("server finished", transcript.toByteArray());
                byte[] finishedHs = wrapHandshake(HS_FINISHED, serverVerify);
                transcript.write(finishedHs);
                writeEncryptedRecord(CONTENT_HANDSHAKE, finishedHs);

                handshakeDone = true;
                state = State.CONNECTED;
            } else {
                throw new IllegalStateException("Unexpected handshake message " + msgType + " in state " + state);
            }
        }

        private void onClientHelloParsed(int clientVer, byte[] crand, List<Integer> suites) throws Exception {
            if (clientVer >= VERSION_TLS_1_2) {
                version = VERSION_TLS_1_2;
            } else if (clientVer == VERSION_TLS_1_1) {
                version = VERSION_TLS_1_1;
            } else {
                version = VERSION_TLS_1_0;
            }
            clientRandom = crand;

            if (suites.contains(CIPHER_RSA_AES_128_CBC_SHA)) {
                cipherSuite = CIPHER_RSA_AES_128_CBC_SHA;
            } else if (suites.contains(CIPHER_RSA_AES_256_CBC_SHA)) {
                cipherSuite = CIPHER_RSA_AES_256_CBC_SHA;
            } else {
                cipherSuite = CIPHER_RSA_AES_128_CBC_SHA;
            }

            serverRandom = new byte[32];
            random.nextBytes(serverRandom);

            byte[] sessionId = new byte[16];
            random.nextBytes(sessionId);

            // ServerHello
            ByteArrayOutputStream sh = new ByteArrayOutputStream();
            sh.write(ByteUtil.dump16be(version));
            sh.write(serverRandom);
            sh.write(sessionId.length);
            sh.write(sessionId);
            sh.write(ByteUtil.dump16be(cipherSuite));
            sh.write(0); // compression null
            byte[] shHs = wrapHandshake(HS_SERVER_HELLO, sh.toByteArray());
            transcript.write(shHs);
            writePlaintextRecord(CONTENT_HANDSHAKE, shHs);

            // Certificate
            ByteArrayOutputStream certList = new ByteArrayOutputStream();
            for (byte[] der : identity.certChainDer) {
                certList.write(dump24be(der.length));
                certList.write(der);
            }
            byte[] certListBytes = certList.toByteArray();
            byte[] certMsgBody = ByteUtil.concat(dump24be(certListBytes.length), certListBytes);
            byte[] certHs = wrapHandshake(HS_CERTIFICATE, certMsgBody);
            transcript.write(certHs);
            writePlaintextRecord(CONTENT_HANDSHAKE, certHs);

            // ServerHelloDone
            byte[] doneHs = wrapHandshake(HS_SERVER_HELLO_DONE, new byte[0]);
            transcript.write(doneHs);
            writePlaintextRecord(CONTENT_HANDSHAKE, doneHs);

            state = State.WAIT_CLIENT_KEY_EXCHANGE;
        }

        private void deriveKeys(byte[] preMaster) throws Exception {
            masterSecret = prf(preMaster, "master secret", ByteUtil.concat(clientRandom, serverRandom), 48);
            int encKeyLen = (cipherSuite == CIPHER_RSA_AES_256_CBC_SHA) ? 32 : 16;
            int macKeyLen = 20;
            int ivLen = 16;
            int total = 2 * macKeyLen + 2 * encKeyLen + 2 * ivLen;
            byte[] kb = prf(masterSecret, "key expansion", ByteUtil.concat(serverRandom, clientRandom), total);
            int p = 0;
            clientMacKey = ByteUtil.slice(kb, p, p + macKeyLen); p += macKeyLen;
            serverMacKey = ByteUtil.slice(kb, p, p + macKeyLen); p += macKeyLen;
            clientEncKey = ByteUtil.slice(kb, p, p + encKeyLen); p += encKeyLen;
            serverEncKey = ByteUtil.slice(kb, p, p + encKeyLen); p += encKeyLen;
            clientIv = ByteUtil.slice(kb, p, p + ivLen); p += ivLen;
            serverIv = ByteUtil.slice(kb, p, p + ivLen);
        }

        private byte[] computeVerifyData(String label, byte[] handshakeData) throws Exception {
            byte[] seed;
            if (version >= VERSION_TLS_1_2) {
                seed = MessageDigest.getInstance("SHA-256").digest(handshakeData);
            } else {
                byte[] md5 = MessageDigest.getInstance("MD5").digest(handshakeData);
                byte[] sha1 = MessageDigest.getInstance("SHA-1").digest(handshakeData);
                seed = ByteUtil.concat(md5, sha1);
            }
            return prf(masterSecret, label, seed, 12);
        }

        private byte[] prf(byte[] secret, String label, byte[] seed, int outLen) throws Exception {
            byte[] labelSeed = ByteUtil.concat(label.getBytes(StandardCharsets.ISO_8859_1), seed);
            if (version >= VERSION_TLS_1_2) {
                return pHash("HmacSHA256", secret, labelSeed, outLen);
            }
            int half = (secret.length + 1) / 2;
            byte[] s1 = ByteUtil.slice(secret, 0, half);
            byte[] s2 = ByteUtil.slice(secret, secret.length - half, secret.length);
            byte[] md5 = pHash("HmacMD5", s1, labelSeed, outLen);
            byte[] sha1 = pHash("HmacSHA1", s2, labelSeed, outLen);
            byte[] out = new byte[outLen];
            for (int i = 0; i < outLen; i++) {
                out[i] = (byte) (md5[i] ^ sha1[i]);
            }
            return out;
        }

        private static byte[] pHash(String algo, byte[] secret, byte[] seed, int outLen) throws Exception {
            Mac mac = Mac.getInstance(algo);
            mac.init(new SecretKeySpec(secret, algo));
            ByteArrayOutputStream out = new ByteArrayOutputStream(outLen + 32);
            byte[] a = seed;
            while (out.size() < outLen) {
                a = mac.doFinal(a);
                out.write(mac.doFinal(ByteUtil.concat(a, seed)));
            }
            return ByteUtil.slice(out.toByteArray(), 0, outLen);
        }

        private byte[] computeRecordMac(byte[] macKey, long seq, int contentType, byte[] data) throws Exception {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(macKey, "HmacSHA1"));
            byte[] header = new byte[13];
            for (int i = 0; i < 8; i++) {
                header[i] = (byte) ((seq >>> (56 - 8 * i)) & 0xFF);
            }
            header[8] = (byte) contentType;
            header[9] = (byte) ((version >>> 8) & 0xFF);
            header[10] = (byte) (version & 0xFF);
            header[11] = (byte) ((data.length >>> 8) & 0xFF);
            header[12] = (byte) (data.length & 0xFF);
            mac.update(header);
            mac.update(data);
            return mac.doFinal();
        }

        private byte[] decryptRecord(int contentType, byte[] recordData) throws Exception {
            byte[] iv;
            byte[] ciphertext;
            if (version >= VERSION_TLS_1_1) {
                iv = ByteUtil.slice(recordData, 0, 16);
                ciphertext = ByteUtil.slice(recordData, 16, recordData.length);
            } else {
                iv = clientIv;
                ciphertext = recordData;
                clientIv = ByteUtil.slice(ciphertext, ciphertext.length - 16, ciphertext.length);
            }
            Cipher aes = Cipher.getInstance("AES/CBC/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(clientEncKey, "AES"), new IvParameterSpec(iv));
            byte[] plain = aes.doFinal(ciphertext);

            int padLen = plain[plain.length - 1] & 0xFF;
            int totalPad = padLen + 1;
            if (totalPad > plain.length) {
                throw new IOException("Invalid TLS CBC padding");
            }
            int dataAndMacLen = plain.length - totalPad;
            if (dataAndMacLen < 20) {
                throw new IOException("TLS record too short for MAC");
            }
            byte[] data = ByteUtil.slice(plain, 0, dataAndMacLen - 20);
            byte[] recvMac = ByteUtil.slice(plain, dataAndMacLen - 20, dataAndMacLen);
            byte[] calcMac = computeRecordMac(clientMacKey, clientSeq++, contentType, data);
            if (!MessageDigest.isEqual(recvMac, calcMac)) {
                throw new IOException("TLS record MAC verification failed");
            }
            return data;
        }

        private void writeEncryptedRecord(int contentType, byte[] data) throws Exception {
            byte[] mac = computeRecordMac(serverMacKey, serverSeq++, contentType, data);
            byte[] content = ByteUtil.concat(data, mac);
            int padLen = 16 - ((content.length + 1) % 16);
            if (padLen == 16) padLen = 0;
            byte[] padded = Arrays.copyOf(content, content.length + padLen + 1);
            Arrays.fill(padded, content.length, padded.length, (byte) padLen);

            byte[] iv;
            if (version >= VERSION_TLS_1_1) {
                iv = new byte[16];
                random.nextBytes(iv);
            } else {
                iv = serverIv;
            }
            Cipher aes = Cipher.getInstance("AES/CBC/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(serverEncKey, "AES"), new IvParameterSpec(iv));
            byte[] ciphertext = aes.doFinal(padded);
            if (version == VERSION_TLS_1_0) {
                serverIv = ByteUtil.slice(ciphertext, ciphertext.length - 16, ciphertext.length);
                writePlaintextRecord(contentType, ciphertext);
            } else {
                writePlaintextRecord(contentType, ByteUtil.concat(iv, ciphertext));
            }
        }

        private void writePlaintextRecord(int contentType, byte[] payload) {
            outBuffer.write(contentType);
            outBuffer.write((version >>> 8) & 0xFF);
            outBuffer.write(version & 0xFF);
            outBuffer.write((payload.length >>> 8) & 0xFF);
            outBuffer.write(payload.length & 0xFF);
            outBuffer.write(payload, 0, payload.length);
        }

        private static byte[] wrapHandshake(int msgType, byte[] body) {
            return ByteUtil.concat(new byte[] { (byte) msgType }, dump24be(body.length), body);
        }

        private static byte[] dump24be(int v) {
            return new byte[] {
                    (byte) ((v >>> 16) & 0xFF),
                    (byte) ((v >>> 8) & 0xFF),
                    (byte) (v & 0xFF)
            };
        }
    }
}

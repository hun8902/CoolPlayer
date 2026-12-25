package com.coolplayer.android;

import java.security.*;
import java.security.spec.AlgorithmParameterSpec;
import javax.crypto.MacSpi;
import org.bouncycastle.crypto.digests.MD4Digest;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.macs.CMac;
import org.bouncycastle.crypto.params.KeyParameter;

/**
 * The two algorithms SMB sign-in and SMB3 signing need. The full Bouncy Castle provider looks its
 * classes up by name, and those are removed from the release build.
 */
final class SmbCrypto extends Provider {
  private static boolean installed;

  static synchronized void install() {
    if (installed) return;
    installed = true;
    try {
      jcifs.util.Crypto.initProvider(new SmbCrypto());
    } catch (RuntimeException alreadyChosen) {
      // Another connection has started with the provider that was there first.
    }
  }

  SmbCrypto() {
    super("CoolPlayerSmb", 1.0, "MD4 and AES-CMAC for SMB");
    putService(new Service(this, "MessageDigest", "MD4", Md4.class.getName(), null, null) {
      @Override public Object newInstance(Object parameter) { return new Md4(); }
    });
    putService(new Service(this, "Mac", "AESCMAC", Cmac.class.getName(), null, null) {
      @Override public Object newInstance(Object parameter) { return new Cmac(); }
      @Override public boolean supportsParameter(Object parameter) { return true; }
    });
  }

  static final class Md4 extends MessageDigestSpi {
    private final MD4Digest digest = new MD4Digest();

    @Override protected int engineGetDigestLength() { return digest.getDigestSize(); }
    @Override protected void engineUpdate(byte input) { digest.update(input); }
    @Override protected void engineUpdate(byte[] input, int offset, int length) { digest.update(input, offset, length); }
    @Override protected void engineReset() { digest.reset(); }
    @Override protected byte[] engineDigest() {
      byte[] out = new byte[digest.getDigestSize()];
      digest.doFinal(out, 0);
      return out;
    }
  }

  static final class Cmac extends MacSpi {
    private final CMac mac = new CMac(AESEngine.newInstance());

    @Override protected int engineGetMacLength() { return mac.getMacSize(); }
    @Override protected void engineInit(Key key, AlgorithmParameterSpec spec) { mac.init(new KeyParameter(key.getEncoded())); }
    @Override protected void engineUpdate(byte input) { mac.update(input); }
    @Override protected void engineUpdate(byte[] input, int offset, int length) { mac.update(input, offset, length); }
    @Override protected void engineReset() { mac.reset(); }
    @Override protected byte[] engineDoFinal() {
      byte[] out = new byte[mac.getMacSize()];
      mac.doFinal(out, 0);
      return out;
    }
  }
}

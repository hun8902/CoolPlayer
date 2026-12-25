package com.coolplayer.android;

import android.content.*;
import android.net.*;
import android.security.keystore.*;
import android.util.AtomicFile;
import android.util.Base64;
import android.util.Log;
import com.coolplayer.android.RemoteFiles.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

/**
 * Servers the listener has signed in to. A password is stored only when they want it to be, encrypted
 * with a key that stays in the phone's key store, in a file that is never backed up.
 */
final class RemoteLogins {
  private static final String ALIAS = "coolplayer.servers.v1", FILE = "servers.json";
  /** Slow networks must not hold up the library's own file work. */
  static final ExecutorService work = Executors.newCachedThreadPool(r -> {
    Thread t = new Thread(r, "CoolPlayer-server");
    t.setDaemon(true);
    return t;
  });

  static final class Login {
    final String id;
    String name = "", address = "", user = "";
    /** Ask for the password each time, and leave none on the phone. */
    boolean ask;
    /** The listener has read the warning about an unencrypted connection. */
    boolean plain;
    /** Lives until the app closes, for a Mac paired with its own certificate. */
    boolean temporary;
    String sealed = "";
    SSLSocketFactoryPair trust;

    Login(String id) { this.id = id; }

    URI root() throws Failure { return RemoteFiles.address(address); }

    boolean smb() { return address.startsWith("smb:"); }

    boolean list() { return address.matches("(?i).+\\.m3u8?"); }

    String kind() { return smb() ? "SMB" : list() ? "M3U" : "WebDAV"; }

    /** Never includes the password. */
    @Override public String toString() { return kind() + " " + name; }
  }

  static final class SSLSocketFactoryPair {
    final javax.net.ssl.SSLSocketFactory sockets;
    final javax.net.ssl.X509TrustManager manager;

    SSLSocketFactoryPair(javax.net.ssl.SSLSocketFactory s, javax.net.ssl.X509TrustManager m) {
      sockets = s;
      manager = m;
    }
  }

  private static LinkedHashMap<String, Login> logins;
  private static final Map<String, String> entered = new HashMap<>();
  private static final Map<String, RemoteFiles> clients = new HashMap<>();

  static String fresh() {
    byte[] b = new byte[8];
    new SecureRandom().nextBytes(b);
    StringBuilder s = new StringBuilder();
    for (byte v : b) s.append(String.format(Locale.ROOT, "%02x", v & 255));
    return s.toString();
  }

  /**
   * The same server and user always get the same ID, so songs in a restored library play again once
   * the server is added back.
   */
  static synchronized String identity(Context c, Login l) {
    load(c);
    try {
      URI root = l.root();
      String id = RemoteTracks.id((root.getScheme() + "://" + root.getRawAuthority()).toLowerCase(Locale.ROOT)
          + "\n" + l.user).substring(RemoteTracks.PREFIX.length());
      return logins.containsKey(id) ? fresh() : id;
    } catch (Failure e) {
      return fresh();
    }
  }

  static synchronized Login temporary(Context c, String name, String address, SSLSocketFactoryPair trust) {
    load(c);
    Login l = new Login(fresh());
    l.name = name;
    l.address = address;
    l.trust = trust;
    l.temporary = true;
    logins.put(l.id, l);
    return l;
  }

  private static AtomicFile file(Context c) {
    return new AtomicFile(new File(c.getNoBackupFilesDir(), FILE));
  }

  private static void load(Context c) {
    if (logins != null) return;
    logins = new LinkedHashMap<>();
    try {
      JSONArray all = new JSONArray(new String(file(c).readFully(), StandardCharsets.UTF_8));
      for (int i = 0; i < all.length(); i++) {
        JSONObject j = all.getJSONObject(i);
        String id = j.getString("id");
        if (!id.matches("[0-9a-z]{8,40}")) continue;
        Login l = new Login(id);
        l.name = j.optString("name");
        l.address = j.optString("address");
        l.user = j.optString("user");
        l.ask = j.optBoolean("ask");
        l.plain = j.optBoolean("plain");
        l.sealed = j.optString("password");
        logins.put(id, l);
      }
    } catch (FileNotFoundException first) {
      // Nothing saved yet.
    } catch (IOException | JSONException e) {
      Log.w("CoolPlayer", "Saved servers could not be read");
    }
    SharedPreferences old = c.getSharedPreferences("music_servers", 0);
    List<String> moved = new ArrayList<>();
    for (Map.Entry<String, ?> e : old.getAll().entrySet())
      if (e.getKey().startsWith("server.") && e.getValue() instanceof String) {
        Login l = new Login(fresh());
        l.name = e.getKey().substring(7);
        l.address = (String) e.getValue();
        logins.put(l.id, l);
        moved.add(e.getKey());
      }
    if (!moved.isEmpty() && store(c)) {
      SharedPreferences.Editor edit = old.edit();
      for (String key : moved) edit.remove(key);
      edit.apply();
    }
  }

  private static boolean store(Context c) {
    AtomicFile f = file(c);
    FileOutputStream out = null;
    try {
      JSONArray all = new JSONArray();
      for (Login l : logins.values())
        if (!l.temporary)
          all.put(new JSONObject().put("id", l.id).put("name", l.name).put("address", l.address)
              .put("user", l.user).put("ask", l.ask).put("plain", l.plain).put("password", l.sealed));
      out = f.startWrite();
      out.write(all.toString().getBytes(StandardCharsets.UTF_8));
      f.finishWrite(out);
      return true;
    } catch (IOException | JSONException e) {
      if (out != null) f.failWrite(out);
      return false;
    }
  }

  static synchronized List<Login> all(Context c) {
    load(c);
    List<Login> list = new ArrayList<>();
    for (Login l : logins.values()) if (!l.temporary) list.add(l);
    return list;
  }

  static synchronized Login find(Context c, String id) {
    load(c);
    return logins.get(id);
  }

  private static byte[] binding(Login l) {
    return (l.id + "\n" + l.address + "\n" + l.user).getBytes(StandardCharsets.UTF_8);
  }

  private static SecretKey key() throws GeneralSecurityException, IOException {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    Key existing = store.getKey(ALIAS, null);
    if (existing != null) return (SecretKey) existing;
    KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
    g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build());
    return g.generateKey();
  }

  private static String seal(Login l, String password) throws GeneralSecurityException, IOException {
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, key());
    c.updateAAD(binding(l));
    byte[] text = c.doFinal(password.getBytes(StandardCharsets.UTF_8));
    return Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + "." + Base64.encodeToString(text, Base64.NO_WRAP);
  }

  private static String unseal(Login l) throws GeneralSecurityException, IOException {
    String[] parts = l.sealed.split("\\.");
    if (parts.length != 2) throw new IOException();
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
    c.updateAAD(binding(l));
    return new String(c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
  }

  /** The password to connect with, or null when it has to be typed. */
  private static String password(Login l) {
    String typed = entered.get(l.id);
    if (typed != null) return typed;
    if (l.user.isEmpty() && !l.ask) return "";
    if (l.sealed.isEmpty()) return null;
    try {
      return unseal(l);
    } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
      return null;
    }
  }

  static synchronized boolean needsPassword(Login l) { return password(l) == null; }

  /**
   * @param password what was typed, or null to keep the one that is already there.
   * @return false when the phone could not store it.
   */
  static synchronized boolean save(Context c, Login next, String password) {
    load(c);
    Login before = logins.get(next.id);
    if (password == null && before != null) password = password(before);
    forget(next.id);
    next.sealed = "";
    if (password != null) entered.put(next.id, password);
    if (password != null && !next.ask && !next.user.isEmpty())
      try {
        next.sealed = seal(next, password);
      } catch (GeneralSecurityException | IOException e) {
        return false;
      }
    logins.put(next.id, next);
    return next.temporary || store(c);
  }

  /** For this run of the app only. */
  static synchronized void enter(Login l, String password) {
    forget(l.id);
    entered.put(l.id, password);
  }

  static synchronized void remove(Context c, Login l) {
    load(c);
    logins.remove(l.id);
    forget(l.id);
    store(c);
  }

  /** Puts a removed server back as it was. */
  static synchronized void restore(Context c, Login l) {
    load(c);
    logins.put(l.id, l);
    store(c);
  }

  private static void forget(String id) {
    entered.remove(id);
    RemoteFiles old = clients.remove(id);
    if (old != null) work.execute(old::close);
  }

  static RemoteFiles make(Login l, String password) throws Failure {
    URI root = l.root();
    if (root.getScheme().equals("smb")) return new RemoteSmb(l.user, password);
    if (root.getScheme().equals("http") && !l.plain) throw new Failure(Problem.PLAIN);
    return new RemoteWeb(root, l.user, password, l.trust == null ? null : l.trust.sockets,
        l.trust == null ? null : l.trust.manager);
  }

  static synchronized RemoteFiles open(Context c, Login l) throws Failure {
    RemoteFiles client = clients.get(l.id);
    if (client != null) return client;
    String password = password(l);
    if (password == null) throw new Failure(Problem.PASSWORD);
    client = make(l, password);
    clients.put(l.id, client);
    return client;
  }

  /** Why the phone may not reach this server right now, or null. */
  static Problem blocked(Context c, URI server) {
    String host = RemoteFiles.host(server);
    if (host.equals("localhost") || host.startsWith("127.")) return null;
    ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
    NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
    if (n == null) return Problem.OFFLINE;
    return !c.getSharedPreferences("music_servers", 0).getBoolean("wifi", true) || local(n) ? null : Problem.WIFI;
  }

  static boolean local(NetworkCapabilities n) {
    return n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || n.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
  }
}

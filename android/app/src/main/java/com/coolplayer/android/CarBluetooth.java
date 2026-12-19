package com.coolplayer.android;

import android.Manifest;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import java.util.*;

/** Watches connected audio profiles without scanning or connecting to any devices. */
final class CarBluetooth implements CarScreenAwake.BluetoothSource {
  static final int PERMISSION = 91;
  private final MainActivity activity;
  private final Context context;
  private final Map<Integer,BluetoothProfile> profiles = new HashMap<>();
  private final Set<Integer> pendingProfiles = new HashSet<>();
  private BluetoothAdapter adapter;
  private Runnable changed = () -> {};
  private boolean started, registered, carConnected, permissionPending, pickerPending, requestScheduled;
  private final Runnable permissionRequest = this::requestIfVisible;
  private void requestIfVisible() {
    requestScheduled = false;
    if (activity.carScreenAwake != null && activity.carScreenAwake.needsBluetoothPermission()
        && !allowed() && !asked()) askPermission();
  }
  private final BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
    @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
      pendingProfiles.remove(profile);
      if (!started) { close(profile, proxy); return; }
      profiles.put(profile, proxy); refresh();
    }
    @Override public void onServiceDisconnected(int profile) { profiles.remove(profile); pendingProfiles.remove(profile); refresh(); }
  };
  private final BroadcastReceiver receiver = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) { openProfiles(); refresh(); }
  };

  CarBluetooth(Context context) {
    this.context = context;
    this.activity = context instanceof MainActivity ? (MainActivity) context : null;
  }

  private boolean allowed() {
    return Build.VERSION.SDK_INT < 31
        || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            == PackageManager.PERMISSION_GRANTED;
  }

  private boolean asked() {
    return context
        .getSharedPreferences("settings", 0)
        .getBoolean("carBluetoothPermissionAsked", false);
  }

  private void askPermission() {
    if (Build.VERSION.SDK_INT < 31 || allowed() || permissionPending) return;
    permissionPending = true;
    context
        .getSharedPreferences("settings", 0)
        .edit()
        .putBoolean("carBluetoothPermissionAsked", true)
        .apply();
    activity.requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},PERMISSION);
  }
  @Override public void start(Runnable changed) {
    this.changed = changed; started = true;
    BluetoothManager manager = context.getSystemService(BluetoothManager.class);
    adapter = manager == null ? null : manager.getAdapter();
    IntentFilter filter = new IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
    filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
    filter.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
    if (!registered) {
      ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED);
      registered = true;
    }
    openProfiles(); refresh();
  }
  @android.annotation.SuppressLint("MissingPermission")
  private void openProfiles() {
    if (!started || adapter == null || !allowed()) return;
    try {
      for (int profile : Build.VERSION.SDK_INT >= 33
          ? new int[]{BluetoothProfile.A2DP,BluetoothProfile.HEADSET,BluetoothProfile.LE_AUDIO}
          : new int[]{BluetoothProfile.A2DP,BluetoothProfile.HEADSET})
        if (!profiles.containsKey(profile) && pendingProfiles.add(profile)) {
          if (!adapter.getProfileProxy(context, listener, profile)) pendingProfiles.remove(profile);
        }
    } catch (SecurityException ignored) { pendingProfiles.clear(); }
  }
  private void close(int profile, BluetoothProfile proxy) {
    try { if (adapter != null) adapter.closeProfileProxy(profile,proxy); } catch (SecurityException ignored) { }
  }
  @Override public void stop() {
    started = false;
    if (activity != null) activity.handler.removeCallbacks(permissionRequest);
    requestScheduled = false;
    if (registered) {
      context.unregisterReceiver(receiver);
      registered = false;
    }
    for (Map.Entry<Integer,BluetoothProfile> e : profiles.entrySet()) close(e.getKey(),e.getValue());
    profiles.clear();pendingProfiles.clear();carConnected = false;
  }
  static boolean isCar(int deviceClass, String address, String chosen) {
    return deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
        || (!chosen.isEmpty() && chosen.equals(address));
  }
  @android.annotation.SuppressLint("MissingPermission")
  private void refresh() {
    boolean connected = false;
    if (started && allowed()) try {
        String chosen =
            context.getSharedPreferences("settings", 0).getString("carBluetoothAddress", "");
      for (BluetoothProfile profile : profiles.values()) for (BluetoothDevice device : profile.getConnectedDevices()) {
        BluetoothClass type = device.getBluetoothClass();
        if (isCar(type == null ? -1 : type.getDeviceClass(),device.getAddress(),chosen)) connected = true;
      }
    } catch (SecurityException ignored) { }
    carConnected = connected;changed.run();
  }
  @Override public boolean connected() { return carConnected; }
  @Override public void requestPermissionIfNeeded() {
    if (adapter != null && !allowed() && !asked() && !requestScheduled && !permissionPending) {
      requestScheduled = true;activity.handler.postDelayed(permissionRequest,600);
    }
  }
  @Override public void permissionResult() {
    permissionPending = false;openProfiles();refresh();
    if (pickerPending) {pickerPending = false;
      if (allowed()) showPicker();
      else activity.toast("차량 블루투스를 지정하려면 근처 기기 권한을 허용해 주세요.");
    }
  }
  @Override @android.annotation.SuppressLint("MissingPermission")
  public void showPicker() {
    if (adapter == null) {activity.toast("이 기기에서 블루투스를 사용할 수 없습니다.");return;}
    if (!allowed()) {pickerPending = true;askPermission();return;}
    try {
      ArrayList<BluetoothDevice> devices = new ArrayList<>(adapter.getBondedDevices());
      devices.sort(Comparator.comparing(d -> d.getName() == null ? d.getAddress() : d.getName(),String.CASE_INSENSITIVE_ORDER));
      String chosen =
          context.getSharedPreferences("settings", 0).getString("carBluetoothAddress", "");
      String[] names = new String[devices.size()+1];names[0] = "차량용 기기 자동 인식";int selected = 0;
      for (int i=0;i<devices.size();i++) {
        BluetoothDevice d = devices.get(i);names[i+1] = d.getName() == null ? d.getAddress() : d.getName();
        if (d.getAddress().equals(chosen)) selected = i+1;
      }
      new SheetDialog.Builder(activity)
          .setTitle("차량 블루투스 기기")
          .setSingleChoiceItems(
              names,
              selected,
              (dialog, which) -> {
                context
                    .getSharedPreferences("settings", 0)
                    .edit()
                    .putString(
                        "carBluetoothAddress",
                        which == 0 ? "" : devices.get(which - 1).getAddress())
                    .apply();
                refresh();
                dialog.dismiss();
              })
          .setNegativeButton("취소", null)
          .show();
    } catch (SecurityException e) {activity.toast("근처 기기 권한을 확인해 주세요.");}
  }
}

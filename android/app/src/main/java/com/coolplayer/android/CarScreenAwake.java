package com.coolplayer.android;

import android.app.Activity;
import android.view.WindowManager;
import androidx.car.app.connection.CarConnection;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

/** Holds only this foreground window awake, never changes the device's timeout. */
final class CarScreenAwake {
  interface BluetoothSource {
    void start(Runnable changed);
    void stop();
    boolean connected();
    void requestPermissionIfNeeded();
    void showPicker();
    void permissionResult();
  }
  private final Activity activity;
  private final LiveData<Integer> connection;
  final BluetoothSource bluetooth;
  private final Observer<Integer> observer;
  private boolean started, resumed, lyrics;
  private int connectionType;

  CarScreenAwake(MainActivity activity) {
    this(activity, new CarConnection(activity).getType(), new CarBluetooth(activity));
  }
  CarScreenAwake(Activity activity, LiveData<Integer> connection, BluetoothSource bluetooth) {
    this.activity = activity; this.connection = connection; this.bluetooth = bluetooth;
    observer = value -> { connectionType = value == null ? CarConnection.CONNECTION_TYPE_NOT_CONNECTED : value; update(); };
  }
  void start() {
    if (started) return;
    started = true;
    connection.observeForever(observer);
    bluetooth.start(this::update);
    update();
  }
  void resume() { resumed = true; update(); }
  void pause() { resumed = false; update(); }
  void stop() {
    resumed = false;
    if (started) {
      started = false; connection.removeObserver(observer); bluetooth.stop();
    }
    connectionType = CarConnection.CONNECTION_TYPE_NOT_CONNECTED;
    update();
  }
  void setLyricsVisible(boolean value) {
    if (lyrics == value) return;
    lyrics = value; update();
  }
  boolean needsBluetoothPermission() {
    return started && resumed && lyrics && !projected();
  }
  private boolean projected() {
    return connectionType == CarConnection.CONNECTION_TYPE_PROJECTION || connectionType == CarConnection.CONNECTION_TYPE_NATIVE;
  }

  boolean inVehicle() {
    return started && (projected() || bluetooth.connected());
  }

  private void update() {
    if (activity instanceof MainActivity) ((MainActivity) activity).vehicleChanged(inVehicle());
    boolean keep = started && resumed && lyrics && (projected() || bluetooth.connected());
    if (keep) activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    else activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    if (needsBluetoothPermission()) bluetooth.requestPermissionIfNeeded();
  }
}

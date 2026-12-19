package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.bluetooth.BluetoothClass;
import android.provider.Settings;
import androidx.lifecycle.MutableLiveData;
import androidx.car.app.connection.CarConnection;

public final class CarAwakeRegression extends Instrumentation {
  int count;
  static final class FakeBluetooth implements CarScreenAwake.BluetoothSource {
    Runnable changed=()->{};boolean on,started;
    public void start(Runnable c){changed=c;started=true;}
    public void stop(){started=false;on=false;}
    public boolean connected(){return on;}
    public void requestPermissionIfNeeded(){}
    public void showPicker(){}
    public void permissionResult(){}
    void set(boolean value){on=value;changed.run();}
  }
  void check(boolean v,String msg){if(!v)throw new AssertionError(msg);count++;}
  boolean awake(MainActivity a){return (a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)!=0;}
  @Override public void onCreate(Bundle args){super.onCreate(args);start();}
  @Override public void onStart(){
    Bundle result=new Bundle();MainActivity activity=null;
    try {
      int timeout=Settings.System.getInt(getTargetContext().getContentResolver(),Settings.System.SCREEN_OFF_TIMEOUT);
      activity=(MainActivity)startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      final MainActivity a=activity;
      for(int i=0;i<100 && a.library==null;i++) {waitForIdleSync();Thread.sleep(50);}
      if(a.library==null)throw new AssertionError("library initialization");
      runOnMainSync(()->{
        a.carScreenAwake.stop();
        MutableLiveData<Integer> connection=new MutableLiveData<>(CarConnection.CONNECTION_TYPE_NOT_CONNECTED);
        FakeBluetooth bt=new FakeBluetooth();
        a.carScreenAwake=new CarScreenAwake(a,connection,bt);
        a.carScreenAwake.start();a.carScreenAwake.resume();
        a.now=true;a.fullLyrics=true;a.render();
        check(!awake(a),"no vehicle does not keep screen awake");
        connection.setValue(CarConnection.CONNECTION_TYPE_PROJECTION);
        check(awake(a),"Android Auto + full lyrics stays awake");
        a.fullLyrics=false;a.render();check(!awake(a),"leaving full lyrics clears flag");
        a.fullLyrics=true;a.render();check(awake(a),"return to full lyrics restores flag");
        callActivityOnPause(a);check(!awake(a),"background pause clears flag");
        callActivityOnResume(a);check(awake(a),"foreground resume restores flag");
        connection.setValue(CarConnection.CONNECTION_TYPE_NOT_CONNECTED);check(!awake(a),"projection disconnect clears flag");
        bt.set(true);check(awake(a),"vehicle Bluetooth + full lyrics stays awake");
        bt.set(false);check(!awake(a),"Bluetooth disconnect clears flag");
        connection.setValue(CarConnection.CONNECTION_TYPE_NATIVE);check(awake(a),"native car host supported");
        a.now=false;a.render();check(!awake(a),"library screen does not stay awake");
        a.now=true;a.render();check(awake(a),"full lyrics after library stays awake");
        callActivityOnPause(a);callActivityOnStop(a);
        check(!awake(a),"stop releases window flag");check(!connection.hasObservers(),"stop removes connection observer");check(!bt.started,"stop closes Bluetooth source");
        callActivityOnStart(a);callActivityOnResume(a);check(awake(a),"resume queries current car state");
        check(CarBluetooth.isCar(BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,"car",""),"car device classification");
        check(!CarBluetooth.isCar(BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,"earbuds",""),"headphones not treated as car");
        check(!CarBluetooth.isCar(BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,"earbuds",""),"generic handsfree not automatically a car");
        check(CarBluetooth.isCar(-1,"chosen-car","chosen-car"),"explicit vehicle supports unknown class");
        check(!CarBluetooth.isCar(-1,"different","chosen-car"),"other paired device not selected car");
        check(!CarBluetooth.isCar(-1,"",""),"empty address cannot count as selected car");
        a.carScreenAwake.stop();
      });
      check(timeout==Settings.System.getInt(getTargetContext().getContentResolver(),Settings.System.SCREEN_OFF_TIMEOUT),"system timeout remains unchanged");
      result.putString("stream","PASS "+count+" checks: actual Activity window flag, AA/native/vehicle Bluetooth states, fullscreen exit, pause/stop/resume, no headphones, observer cleanup, global timeout unchanged. Bluetooth hardware pairing is simulated.\n");finish(-1,result);
    }catch(Throwable e){result.putString("stream","FAIL after "+count+": "+android.util.Log.getStackTraceString(e));finish(0,result);}
    finally{if(activity!=null){MainActivity a=activity;runOnMainSync(a::finish);}}
  }
}

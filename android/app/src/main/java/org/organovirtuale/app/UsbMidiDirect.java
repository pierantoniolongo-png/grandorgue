// Reads a class compliant USB MIDI device directly with the USB host API,
// without the Android MIDI service: the MIDI streaming interfaces are
// claimed and their IN endpoints (bulk or interrupt) are read in USB-MIDI
// event packets of four bytes.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class UsbMidiDirect {
  /** Receives the MIDI bytes of one cable (one MIDI jack) */
  interface Sink {
    void onBytes(String name, byte[] data, int offset, int count);
  }

  /** Receives the state of a device */
  interface StateListener {
    void onState(int id, String state, List<String> names);
  }

  /** The port name of a cable */
  interface Namer {
    String name(int cable);
  }

  private static final String ACTION_PERMISSION = "org.organovirtuale.app.USB_MIDI_PERMISSION";
  private static final int USB_CLASS_AUDIO = 1;
  private static final int USB_SUBCLASS_MIDISTREAMING = 3;
  // the number of MIDI bytes in a USB-MIDI event packet, by code index number
  private static final int[] CIN_LENGTH = {0, 0, 2, 3, 3, 1, 2, 3, 3, 3, 3, 3, 2, 2, 3, 1};

  private final Context mContext;
  private final Handler mHandler;
  private final UsbManager mUsb;
  private final Sink mSink;
  private final StateListener mStateListener;
  private final Map<String, Session> mSessions = new HashMap<>(); // by USB device name

  /** An opened device and its reading threads */
  private final class Session {
    volatile int mId; // the MIDI device id the state is reported for
    final UsbDevice mDevice;
    final int mNPorts;
    final Namer mNamer;
    List<String> mNames;
    UsbDeviceConnection mConnection;
    final List<UsbInterface> mInterfaces = new ArrayList<>();
    final List<Thread> mThreads = new ArrayList<>();
    volatile boolean mIsRunning = true;

    Session(int id, UsbDevice device, int nPorts, Namer namer) {
      mId = id;
      mDevice = device;
      mNPorts = nPorts;
      mNamer = namer;
    }
  }

  UsbMidiDirect(Context context, Handler handler, Sink sink, StateListener stateListener) {
    mContext = context;
    mHandler = handler;
    mUsb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
    mSink = sink;
    mStateListener = stateListener;

    BroadcastReceiver receiver =
        new BroadcastReceiver() {
          @Override
          public void onReceive(Context c, Intent intent) {
            UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            boolean isGranted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);

            if (device == null) return;
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction()))
              mHandler.post(() -> stop(device.getDeviceName()));
            else mHandler.post(() -> onPermission(device, isGranted));
          }
        };
    IntentFilter filter = new IntentFilter(ACTION_PERMISSION);

    filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);

    if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
    else context.registerReceiver(receiver, filter);
  }

  synchronized boolean isActive(UsbDevice device) {
    return mSessions.containsKey(device.getDeviceName());
  }

  /**
   * Opens a device, asking the user for the USB permission first if needed. A
   * device already read directly only takes the new MIDI device id.
   */
  void start(int id, UsbDevice device, int nPorts, Namer namer) {
    Session session = new Session(id, device, nPorts, namer);
    Session running;

    synchronized (this) {
      if (mUsb == null) return;
      running = mSessions.get(device.getDeviceName());
      if (running == null) mSessions.put(device.getDeviceName(), session);
    }
    if (running != null) {
      running.mId = id;
      if (running.mNames != null) mStateListener.onState(id, "aperto in modalità USB diretta", running.mNames);
      return;
    }
    if (mUsb.hasPermission(device)) open(session);
    else {
      Intent intent = new Intent(ACTION_PERMISSION).setPackage(mContext.getPackageName());
      int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;

      mUsb.requestPermission(device, PendingIntent.getBroadcast(mContext, id, intent, flags));
    }
  }

  private void onPermission(UsbDevice device, boolean isGranted) {
    List<Session> waiting = new ArrayList<>();

    synchronized (this) {
      for (Session s : mSessions.values())
        if (s.mDevice.getDeviceName().equals(device.getDeviceName()) && s.mConnection == null) waiting.add(s);
    }
    for (Session s : waiting) {
      if (isGranted) open(s);
      else {
        synchronized (this) {
          mSessions.remove(s.mDevice.getDeviceName());
        }
        mStateListener.onState(s.mId, "modalità USB diretta: permesso negato", null);
      }
    }
  }

  private void open(Session session) {
    UsbDeviceConnection connection = mUsb.openDevice(session.mDevice);
    List<String> names = new ArrayList<>();

    if (connection == null) {
      mStateListener.onState(session.mId, "modalità USB diretta: apertura non riuscita", null);
      return;
    }
    session.mConnection = connection;
    for (int i = 0; i < session.mDevice.getInterfaceCount(); i++) {
      UsbInterface intf = session.mDevice.getInterface(i);

      if (intf.getInterfaceClass() == USB_CLASS_AUDIO
          && intf.getInterfaceSubclass() == USB_SUBCLASS_MIDISTREAMING
          && connection.claimInterface(intf, true)) {
        session.mInterfaces.add(intf);
        for (int e = 0; e < intf.getEndpointCount(); e++) {
          UsbEndpoint ep = intf.getEndpoint(e);
          int type = ep.getType();

          if (ep.getDirection() == UsbConstants.USB_DIR_IN
              && (type == UsbConstants.USB_ENDPOINT_XFER_BULK || type == UsbConstants.USB_ENDPOINT_XFER_INT)) {
            Thread t = new Thread(() -> read(session, ep), "usb-midi-" + session.mId);

            t.setPriority(Thread.MAX_PRIORITY);
            session.mThreads.add(t);
          }
        }
      }
    }
    // the port names: one per jack of the device, as the MIDI service names them
    for (int cable = 0; cable < Math.max(1, session.mNPorts); cable++) names.add(session.mNamer.name(cable));
    if (session.mThreads.isEmpty()) {
      stop(session.mDevice.getDeviceName());
      mStateListener.onState(session.mId, "modalità USB diretta: nessuna porta MIDI trovata", null);
      return;
    }
    session.mNames = names;
    for (Thread t : session.mThreads) t.start();
    mStateListener.onState(session.mId, "aperto in modalità USB diretta", names);
  }

  private void read(Session session, UsbEndpoint ep) {
    byte[] buffer = new byte[Math.max(64, ep.getMaxPacketSize())];

    while (session.mIsRunning) {
      int n = session.mConnection.bulkTransfer(ep, buffer, buffer.length, 500);

      // a timeout returns -1 too: keep reading until the session is stopped
      for (int i = 0; i + 3 < n; i += 4) {
        int cin = buffer[i] & 0x0F;
        int cable = (buffer[i] >> 4) & 0x0F;
        int length = CIN_LENGTH[cin];

        if (length > 0) mSink.onBytes(session.mNamer.name(cable), buffer, i + 1, length);
      }
    }
  }

  /** Stops reading a device and gives it back to the system */
  void stop(String usbDeviceName) {
    Session session;

    synchronized (this) {
      session = mSessions.remove(usbDeviceName);
    }
    if (session != null) {
      session.mIsRunning = false;
      for (Thread t : session.mThreads) {
        try {
          t.join(1000);
        } catch (InterruptedException ignored) {
          // closing anyway
        }
      }
      if (session.mConnection != null) {
        for (UsbInterface intf : session.mInterfaces) session.mConnection.releaseInterface(intf);
        session.mConnection.close();
      }
    }
  }
}

/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: aidl -I/storage/emulated/0/projects/lspatch/share/android/src/main/aidl -o/storage/emulated/0/projects/lspatch/share/android/src/main/java /storage/emulated/0/projects/lspatch/share/android/src/main/aidl/org/lsposed/lspatch/share/memedit/IMemEditAgent.aidl
 *
 * DO NOT CHECK THIS FILE INTO A CODE TREE (e.g. git, etc..).
 * ALWAYS GENERATE THIS FILE FROM UPDATED AIDL COMPILER
 * AS A BUILD INTERMEDIATE ONLY. THIS IS NOT SOURCE CODE.
 */
package org.lsposed.lspatch.share.memedit;
/**
 * In-process memory-edit worker hosted inside a liveMemoryEditor-enabled patched app.
 * Speaks raw GameGuardian binary commands without hosting any UI or View hierarchy inside the target app.
 */
public interface IMemEditAgent extends android.os.IInterface
{
  /** Default implementation for IMemEditAgent. */
  public static class Default implements org.lsposed.lspatch.share.memedit.IMemEditAgent
  {
    @Override public org.lsposed.lspatch.share.memedit.MemEditTargetInfo getTargetInfo() throws android.os.RemoteException
    {
      return null;
    }
    @Override public boolean openSession(org.lsposed.lspatch.share.memedit.IMemEditCallback callback) throws android.os.RemoteException
    {
      return false;
    }
    @Override public void sendToDaemon(byte[] chunk, int flags) throws android.os.RemoteException
    {
    }
    @Override public void closeSession() throws android.os.RemoteException
    {
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements org.lsposed.lspatch.share.memedit.IMemEditAgent
  {
    /** Construct the stub and attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an org.lsposed.lspatch.share.memedit.IMemEditAgent interface,
     * generating a proxy if needed.
     */
    public static org.lsposed.lspatch.share.memedit.IMemEditAgent asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof org.lsposed.lspatch.share.memedit.IMemEditAgent))) {
        return ((org.lsposed.lspatch.share.memedit.IMemEditAgent)iin);
      }
      return new org.lsposed.lspatch.share.memedit.IMemEditAgent.Stub.Proxy(obj);
    }
    @Override public android.os.IBinder asBinder()
    {
      return this;
    }
    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException
    {
      java.lang.String descriptor = DESCRIPTOR;
      if (code >= android.os.IBinder.FIRST_CALL_TRANSACTION && code <= android.os.IBinder.LAST_CALL_TRANSACTION) {
        data.enforceInterface(descriptor);
      }
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(descriptor);
        return true;
      }
      switch (code)
      {
        case TRANSACTION_getTargetInfo:
        {
          org.lsposed.lspatch.share.memedit.MemEditTargetInfo _result = this.getTargetInfo();
          reply.writeNoException();
          _Parcel.writeTypedObject(reply, _result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_openSession:
        {
          org.lsposed.lspatch.share.memedit.IMemEditCallback _arg0;
          _arg0 = org.lsposed.lspatch.share.memedit.IMemEditCallback.Stub.asInterface(data.readStrongBinder());
          boolean _result = this.openSession(_arg0);
          reply.writeNoException();
          reply.writeInt(((_result)?(1):(0)));
          break;
        }
        case TRANSACTION_sendToDaemon:
        {
          byte[] _arg0;
          _arg0 = data.createByteArray();
          int _arg1;
          _arg1 = data.readInt();
          this.sendToDaemon(_arg0, _arg1);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_closeSession:
        {
          this.closeSession();
          reply.writeNoException();
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements org.lsposed.lspatch.share.memedit.IMemEditAgent
    {
      private android.os.IBinder mRemote;
      Proxy(android.os.IBinder remote)
      {
        mRemote = remote;
      }
      @Override public android.os.IBinder asBinder()
      {
        return mRemote;
      }
      public java.lang.String getInterfaceDescriptor()
      {
        return DESCRIPTOR;
      }
      @Override public org.lsposed.lspatch.share.memedit.MemEditTargetInfo getTargetInfo() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        org.lsposed.lspatch.share.memedit.MemEditTargetInfo _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getTargetInfo, _data, _reply, 0);
          _reply.readException();
          _result = _Parcel.readTypedObject(_reply, org.lsposed.lspatch.share.memedit.MemEditTargetInfo.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean openSession(org.lsposed.lspatch.share.memedit.IMemEditCallback callback) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeStrongInterface(callback);
          boolean _status = mRemote.transact(Stub.TRANSACTION_openSession, _data, _reply, 0);
          _reply.readException();
          _result = (0!=_reply.readInt());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public void sendToDaemon(byte[] chunk, int flags) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeByteArray(chunk);
          _data.writeInt(flags);
          boolean _status = mRemote.transact(Stub.TRANSACTION_sendToDaemon, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public void closeSession() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_closeSession, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
    }
    static final int TRANSACTION_getTargetInfo = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_openSession = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_sendToDaemon = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_closeSession = (android.os.IBinder.FIRST_CALL_TRANSACTION + 3);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "org.lsposed.lspatch.share.memedit.IMemEditAgent";
  public org.lsposed.lspatch.share.memedit.MemEditTargetInfo getTargetInfo() throws android.os.RemoteException;
  public boolean openSession(org.lsposed.lspatch.share.memedit.IMemEditCallback callback) throws android.os.RemoteException;
  public void sendToDaemon(byte[] chunk, int flags) throws android.os.RemoteException;
  public void closeSession() throws android.os.RemoteException;
  /** @hide */
  static class _Parcel {
    static private <T> T readTypedObject(
        android.os.Parcel parcel,
        android.os.Parcelable.Creator<T> c) {
      if (parcel.readInt() != 0) {
          return c.createFromParcel(parcel);
      } else {
          return null;
      }
    }
    static private <T extends android.os.Parcelable> void writeTypedObject(
        android.os.Parcel parcel, T value, int parcelableFlags) {
      if (value != null) {
        parcel.writeInt(1);
        value.writeToParcel(parcel, parcelableFlags);
      } else {
        parcel.writeInt(0);
      }
    }
  }
}

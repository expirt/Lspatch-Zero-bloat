/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: aidl -I/storage/emulated/0/projects/lspatch/share/android/src/main/aidl -o/storage/emulated/0/projects/lspatch/share/android/src/main/java /storage/emulated/0/projects/lspatch/share/android/src/main/aidl/org/lsposed/lspatch/share/memedit/IMemEditCallback.aidl
 *
 * DO NOT CHECK THIS FILE INTO A CODE TREE (e.g. git, etc..).
 * ALWAYS GENERATE THIS FILE FROM UPDATED AIDL COMPILER
 * AS A BUILD INTERMEDIATE ONLY. THIS IS NOT SOURCE CODE.
 */
package org.lsposed.lspatch.share.memedit;
/** Receives framed GG binary stream output bytes from the patched target's MemEditDaemon. */
public interface IMemEditCallback extends android.os.IInterface
{
  /** Default implementation for IMemEditCallback. */
  public static class Default implements org.lsposed.lspatch.share.memedit.IMemEditCallback
  {
    @Override public void onDaemonBytes(byte[] data, int flags) throws android.os.RemoteException
    {
    }
    @Override public void onDaemonClosed(java.lang.String reason) throws android.os.RemoteException
    {
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements org.lsposed.lspatch.share.memedit.IMemEditCallback
  {
    /** Construct the stub and attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an org.lsposed.lspatch.share.memedit.IMemEditCallback interface,
     * generating a proxy if needed.
     */
    public static org.lsposed.lspatch.share.memedit.IMemEditCallback asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof org.lsposed.lspatch.share.memedit.IMemEditCallback))) {
        return ((org.lsposed.lspatch.share.memedit.IMemEditCallback)iin);
      }
      return new org.lsposed.lspatch.share.memedit.IMemEditCallback.Stub.Proxy(obj);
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
        case TRANSACTION_onDaemonBytes:
        {
          byte[] _arg0;
          _arg0 = data.createByteArray();
          int _arg1;
          _arg1 = data.readInt();
          this.onDaemonBytes(_arg0, _arg1);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_onDaemonClosed:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          this.onDaemonClosed(_arg0);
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
    private static class Proxy implements org.lsposed.lspatch.share.memedit.IMemEditCallback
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
      @Override public void onDaemonBytes(byte[] data, int flags) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeByteArray(data);
          _data.writeInt(flags);
          boolean _status = mRemote.transact(Stub.TRANSACTION_onDaemonBytes, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public void onDaemonClosed(java.lang.String reason) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(reason);
          boolean _status = mRemote.transact(Stub.TRANSACTION_onDaemonClosed, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
    }
    static final int TRANSACTION_onDaemonBytes = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_onDaemonClosed = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "org.lsposed.lspatch.share.memedit.IMemEditCallback";
  public void onDaemonBytes(byte[] data, int flags) throws android.os.RemoteException;
  public void onDaemonClosed(java.lang.String reason) throws android.os.RemoteException;
}

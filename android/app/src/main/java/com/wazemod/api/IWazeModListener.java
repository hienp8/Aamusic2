package com.wazemod.api;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Callback interface implemented by clients consuming traffic alerts from Waze Mod or Wyn Mod
 * over the Morphee shared Binder protocol.
 */
public interface IWazeModListener extends IInterface {
    String DESCRIPTOR = "com.wazemod.api.IWazeModListener";

    void onUpdate(Bundle snapshot) throws RemoteException;

    void onRevoked() throws RemoteException;

    abstract class Stub extends Binder implements IWazeModListener {
        static final int TRANSACTION_onUpdate = IBinder.FIRST_CALL_TRANSACTION + 1; // 2
        static final int TRANSACTION_onRevoked = IBinder.FIRST_CALL_TRANSACTION + 2; // 3

        public Stub() {
            attachInterface(this, DESCRIPTOR);
        }

        public static IWazeModListener asInterface(IBinder obj) {
            if (obj == null) return null;
            IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
            if (iin instanceof IWazeModListener) {
                return (IWazeModListener) iin;
            }
            return new Proxy(obj);
        }

        @Override
        public IBinder asBinder() {
            return this;
        }

        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code >= IBinder.FIRST_CALL_TRANSACTION && code <= IBinder.LAST_CALL_TRANSACTION) {
                data.enforceInterface(DESCRIPTOR);
            }
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESCRIPTOR);
                return true;
            }
            if (code == TRANSACTION_onUpdate) {
                Bundle snapshot = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                onUpdate(snapshot);
                return true;
            }
            if (code == TRANSACTION_onRevoked) {
                onRevoked();
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }

        private static class Proxy implements IWazeModListener {
            private final IBinder mRemote;

            Proxy(IBinder remote) {
                mRemote = remote;
            }

            @Override
            public IBinder asBinder() {
                return mRemote;
            }

            @Override
            public void onUpdate(Bundle snapshot) throws RemoteException {
                Parcel data = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    if (snapshot != null) {
                        data.writeInt(1);
                        snapshot.writeToParcel(data, 0);
                    } else {
                        data.writeInt(0);
                    }
                    mRemote.transact(TRANSACTION_onUpdate, data, null, IBinder.FLAG_ONEWAY);
                } finally {
                    data.recycle();
                }
            }

            @Override
            public void onRevoked() throws RemoteException {
                Parcel data = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    mRemote.transact(TRANSACTION_onRevoked, data, null, IBinder.FLAG_ONEWAY);
                } finally {
                    data.recycle();
                }
            }
        }
    }
}

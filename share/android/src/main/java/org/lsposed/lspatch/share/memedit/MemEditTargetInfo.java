package org.lsposed.lspatch.share.memedit;

import android.os.Parcel;
import android.os.Parcelable;

/** Snapshot metadata describing a live patched app process offering a memory-edit bridge. */
public final class MemEditTargetInfo implements Parcelable {

    public int pid;
    public int uid;
    public String packageName;
    public String label;
    public boolean is64Bit;
    public int rssKb;

    public MemEditTargetInfo() {}

    public MemEditTargetInfo(int pid, int uid, String packageName, String label, boolean is64Bit, int rssKb) {
        this.pid = pid;
        this.uid = uid;
        this.packageName = packageName;
        this.label = label;
        this.is64Bit = is64Bit;
        this.rssKb = rssKb;
    }

    private MemEditTargetInfo(Parcel in) {
        pid = in.readInt();
        uid = in.readInt();
        packageName = in.readString();
        label = in.readString();
        is64Bit = in.readInt() != 0;
        rssKb = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(pid);
        dest.writeInt(uid);
        dest.writeString(packageName);
        dest.writeString(label);
        dest.writeInt(is64Bit ? 1 : 0);
        dest.writeInt(rssKb);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<MemEditTargetInfo> CREATOR = new Creator<MemEditTargetInfo>() {
        @Override
        public MemEditTargetInfo createFromParcel(Parcel in) {
            return new MemEditTargetInfo(in);
        }

        @Override
        public MemEditTargetInfo[] newArray(int size) {
            return new MemEditTargetInfo[size];
        }
    };
}

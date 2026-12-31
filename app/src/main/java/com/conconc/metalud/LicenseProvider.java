package com.conconc.metalud;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/** Verifies the real Binder caller, never a caller-supplied package identity. */
public final class LicenseProvider extends ContentProvider {
    @Override public boolean onCreate(){return true;}
    @Override public Bundle call(String method,String arg,Bundle extras) {
        Bundle result=new Bundle(); result.putString("status","invalid");
        if(!"verifyInstall".equals(method)||arg==null||!arg.matches("[a-f0-9]{64}"))return result;
        try {
            Context c=getContext();String pkg=getCallingPackage();
            if(c==null||pkg==null||c.getPackageManager().getApplicationInfo(pkg,0).uid!=Binder.getCallingUid())return result;
            long identity=Binder.clearCallingIdentity();
            try{
                String receipt=LicenseStore.receipt(c,pkg);
                if(receipt==null){
                    if(LicenseStore.validInstall(c,pkg)!=null)result.putString("status","activation_pending");
                    return result;
                }
                result.putString("receipt",receipt);result.putString("proof",LicenseStore.prove(arg,receipt));result.putString("status","ok");
                return result;
            }finally{Binder.restoreCallingIdentity(identity);}
        }catch(Exception ignored){return result;}
    }
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] selectionArgs,String sortOrder){return null;}
    @Override public String getType(Uri uri){return null;}
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String selection,String[] selectionArgs){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String selection,String[] selectionArgs){throw new UnsupportedOperationException();}
}

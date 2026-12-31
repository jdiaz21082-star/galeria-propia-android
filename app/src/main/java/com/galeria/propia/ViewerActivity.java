package com.galeria.propia;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.FrameLayout;
import java.io.File;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ViewerActivity extends Activity {
    private final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private ImageView image;
    private ProgressBar progress;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().setBackgroundDrawableResource(android.R.color.black);
        FrameLayout root=new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        image=new ImageView(this);
        image.setBackgroundColor(Color.BLACK);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(image,new FrameLayout.LayoutParams(-1,-1));
        progress=new ProgressBar(this);
        FrameLayout.LayoutParams pp=new FrameLayout.LayoutParams(-2,-2,android.view.Gravity.CENTER);
        root.addView(progress,pp);
        setContentView(root);
        image.setOnClickListener(v->finish());
        Uri uri=getIntent().getData();
        String path=getIntent().getStringExtra("photo_path");
        if(uri==null&& (path==null||path.isEmpty())){finish();return;}
        int maxW=Math.max(1080,getResources().getDisplayMetrics().widthPixels*2);
        int maxH=Math.max(1920,getResources().getDisplayMetrics().heightPixels*2);
        decoder.execute(()->{
            Bitmap decoded=uri!=null?decode(uri,maxW,maxH):null;
            if(decoded==null&&path!=null&&!path.isEmpty())decoded=decodeFile(path,maxW,maxH);
            Bitmap result=decoded;
            main.post(()->{
                if(isFinishing()||isDestroyed())return;
                progress.setVisibility(View.GONE);
                if(result!=null)image.setImageBitmap(result);
                else android.widget.Toast.makeText(this,"No se pudo abrir esta fotografía. El archivo puede estar inaccesible o usar un formato no compatible.",android.widget.Toast.LENGTH_SHORT).show();
            });
        });
    }

    private Bitmap decode(Uri uri,int maxW,int maxH){
        // Prefer ImageDecoder on modern Android. It handles more image formats than BitmapFactory.
        if(Build.VERSION.SDK_INT>=28){
            try{
                android.graphics.ImageDecoder.Source source=android.graphics.ImageDecoder.createSource(getContentResolver(),uri);
                Bitmap bitmap=android.graphics.ImageDecoder.decodeBitmap(source,(decoder,info,src)->{
                    int sample=sampleSize(info.getSize().getWidth(),info.getSize().getHeight(),maxW,maxH);
                    decoder.setTargetSampleSize(sample);
                    decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                });
                if(bitmap!=null)return bitmap;
            }catch(Exception ignored){}
        }
        // BitmapFactory is a second independent decoder, not only an exception fallback.
        try{
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            try(InputStream in=getContentResolver().openInputStream(uri)){
                if(in==null)return null;
                BitmapFactory.decodeStream(in,null,bounds);
            }
            if(bounds.outWidth<=0||bounds.outHeight<=0)return null;
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=sampleSize(bounds.outWidth,bounds.outHeight,maxW,maxH);
            opts.inPreferredConfig=Bitmap.Config.RGB_565;
            opts.inDither=true;
            try(InputStream in=getContentResolver().openInputStream(uri)){
                return in==null?null:BitmapFactory.decodeStream(in,null,opts);
            }
        }catch(Exception ignored){
            return null;
        }
    }

    private Bitmap decodeFile(String path,int maxW,int maxH){
        File file=new File(path);
        if(!file.isFile()||!file.canRead())return null;
        if(Build.VERSION.SDK_INT>=28){
            try{
                return android.graphics.ImageDecoder.decodeBitmap(
                    android.graphics.ImageDecoder.createSource(file),
                    (decoder,info,src)->{
                        decoder.setTargetSampleSize(sampleSize(info.getSize().getWidth(),info.getSize().getHeight(),maxW,maxH));
                        decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
            }catch(Exception ignored){}
        }
        try{
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(path,bounds);
            if(bounds.outWidth<=0||bounds.outHeight<=0)return null;
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=sampleSize(bounds.outWidth,bounds.outHeight,maxW,maxH);
            opts.inPreferredConfig=Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path,opts);
        }catch(Exception ignored){return null;}
    }

    private int sampleSize(int width,int height,int maxW,int maxH){
        int sample=1;
        while((width/(sample*2)>maxW || height/(sample*2)>maxH) && sample<32)sample*=2;
        return sample;
    }

    @Override protected void onDestroy(){decoder.shutdownNow();super.onDestroy();}
}

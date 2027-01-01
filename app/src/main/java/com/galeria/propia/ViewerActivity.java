package com.galeria.propia;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class ViewerActivity extends Activity {
    private static ArrayList<String> photoItems = new ArrayList<>();
    public static void setPhotoItems(ArrayList<String> items) { photoItems = new ArrayList<>(items); }

    // Keep only the newest pending swipe decode; rapid swipes cannot build an unbounded queue.
    private final ThreadPoolExecutor decoder=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<Runnable>(1),r->{Thread t=new Thread(r,"gallery-image-decoder");t.setPriority(Thread.NORM_PRIORITY-1);return t;},
        new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Handler main=new Handler(Looper.getMainLooper());
    private ImageView image;
    private ProgressBar progress;
    private final Matrix baseMatrix=new Matrix();
    private final Matrix imageMatrix=new Matrix();
    private float currentScale=1f;
    private float lastX,lastY;
    private int index=0;
    private Uri currentUri;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().setBackgroundDrawableResource(android.R.color.black);
        FrameLayout root=new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        image=new ImageView(this);
        image.setBackgroundColor(Color.BLACK);
        image.setScaleType(ImageView.ScaleType.MATRIX);
        root.addView(image,new FrameLayout.LayoutParams(-1,-1));
        progress=new ProgressBar(this);
        root.addView(progress,new FrameLayout.LayoutParams(-2,-2,android.view.Gravity.CENTER));
        setContentView(root);

        index=Math.max(0,getIntent().getIntExtra("photo_index",0));
        currentUri=getIntent().getData();
        if(photoItems.isEmpty() && currentUri!=null) photoItems.add(currentUri.toString());
        scaleDetector=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector detector){
                float factor=detector.getScaleFactor();
                float next=Math.max(1f,Math.min(5f,currentScale*factor));
                float applied=next/currentScale;
                imageMatrix.postScale(applied,applied,detector.getFocusX(),detector.getFocusY());
                currentScale=next;
                clampImageMatrix();
                image.setImageMatrix(imageMatrix);
                return true;
            }
        });
        gestureDetector=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){lastX=e.getX();lastY=e.getY();return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                if(currentScale>1.05f) resetZoom();
                else {currentScale=2.5f;imageMatrix.postScale(2.5f,2.5f,e.getX(),e.getY());clampImageMatrix();image.setImageMatrix(imageMatrix);}
                return true;
            }
            @Override public boolean onScroll(MotionEvent first,MotionEvent current,float dx,float dy){
                if(currentScale>1.01f){
                    imageMatrix.postTranslate(-dx,-dy);
                    clampImageMatrix();
                    image.setImageMatrix(imageMatrix);
                    return true;
                }
                return false;
            }
            @Override public boolean onFling(MotionEvent a,MotionEvent b,float vx,float vy){
                if(currentScale>1.05f || a==null || b==null)return false;
                float dx=b.getX()-a.getX();
                if(Math.abs(dx)>90 && Math.abs(vx)>250){
                    if(dx<0)showAt(index+1);else showAt(index-1);
                    return true;
                }
                return false;
            }
        });
        image.setOnTouchListener((v,event)->{
            scaleDetector.onTouchEvent(event);
            gestureDetector.onTouchEvent(event);
            if(event.getAction()==MotionEvent.ACTION_UP || event.getAction()==MotionEvent.ACTION_CANCEL){
                lastX=event.getX();lastY=event.getY();
            }
            return true;
        });
        image.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or_,ob)->{
            if(r-l>0 && b-t>0 && image.getDrawable()!=null)fitImage();
        });
        showAt(index);
    }

    private void showAt(int next){
        if(next<0 || next>=photoItems.size())return;
        index=next;currentUri=Uri.parse(photoItems.get(index));
        resetZoom();progress.setVisibility(View.VISIBLE);image.setImageDrawable(null);
        int maxW=Math.max(1440,getResources().getDisplayMetrics().widthPixels*3);
        int maxH=Math.max(2560,getResources().getDisplayMetrics().heightPixels*3);
        Uri uri=currentUri;
        decoder.execute(()->{
            Bitmap result=decode(uri,maxW,maxH);
            main.post(()->{
                if(isFinishing()||isDestroyed()||!uri.equals(currentUri))return;
                progress.setVisibility(View.GONE);
                if(result!=null){image.setImageBitmap(result);fitImage();}
                else Toast.makeText(this,"No se pudo abrir esta fotografía.",Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void fitImage(){
        if(image.getDrawable()==null)return;
        float vw=image.getWidth(),vh=image.getHeight();
        float iw=image.getDrawable().getIntrinsicWidth(),ih=image.getDrawable().getIntrinsicHeight();
        if(vw<=0||vh<=0||iw<=0||ih<=0)return;
        float scale=Math.min(vw/iw,vh/ih);
        float dx=(vw-iw*scale)/2f,dy=(vh-ih*scale)/2f;
        baseMatrix.reset();baseMatrix.setScale(scale,scale);baseMatrix.postTranslate(dx,dy);
        imageMatrix.set(baseMatrix);currentScale=1f;image.setImageMatrix(imageMatrix);
    }
    private void clampImageMatrix(){
        if(image.getDrawable()==null||image.getWidth()<=0||image.getHeight()<=0)return;
        float[] values=new float[9];imageMatrix.getValues(values);
        float width=image.getDrawable().getIntrinsicWidth()*values[Matrix.MSCALE_X];
        float height=image.getDrawable().getIntrinsicHeight()*values[Matrix.MSCALE_Y];
        float x=values[Matrix.MTRANS_X],y=values[Matrix.MTRANS_Y];
        if(width<=image.getWidth())x=(image.getWidth()-width)/2f;
        else x=Math.max(image.getWidth()-width,Math.min(0,x));
        if(height<=image.getHeight())y=(image.getHeight()-height)/2f;
        else y=Math.max(image.getHeight()-height,Math.min(0,y));
        values[Matrix.MTRANS_X]=x;values[Matrix.MTRANS_Y]=y;imageMatrix.setValues(values);
    }
    private void resetZoom(){currentScale=1f;imageMatrix.set(baseMatrix);image.setImageMatrix(imageMatrix);}

    private Bitmap decode(Uri uri,int maxW,int maxH){
        if(Build.VERSION.SDK_INT>=28){
            try{
                android.graphics.ImageDecoder.Source source=android.graphics.ImageDecoder.createSource(getContentResolver(),uri);
                return android.graphics.ImageDecoder.decodeBitmap(source,(decoder,info,src)->{
                    decoder.setTargetSampleSize(sampleSize(info.getSize().getWidth(),info.getSize().getHeight(),maxW,maxH));
                    decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                });
            }catch(Exception ignored){}
        }
        try{
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)return null;BitmapFactory.decodeStream(in,null,bounds);}
            if(bounds.outWidth<=0||bounds.outHeight<=0)return null;
            BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=sampleSize(bounds.outWidth,bounds.outHeight,maxW,maxH);opts.inPreferredConfig=Bitmap.Config.RGB_565;
            try(InputStream in=getContentResolver().openInputStream(uri)){return in==null?null:BitmapFactory.decodeStream(in,null,opts);}
        }catch(Exception ignored){return null;}
    }
    private int sampleSize(int width,int height,int maxW,int maxH){
        int sample=1;while((width/(sample*2)>maxW||height/(sample*2)>maxH)&&sample<32)sample*=2;return sample;
    }
    @Override public void onBackPressed(){super.onBackPressed();}
    @Override protected void onDestroy(){decoder.shutdownNow();super.onDestroy();}
}

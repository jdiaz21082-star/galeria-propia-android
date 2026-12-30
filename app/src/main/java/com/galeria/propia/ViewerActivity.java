package com.galeria.propia;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Size;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ViewerActivity extends Activity {
    private final ArrayList<String> sequence=new ArrayList<>();
    private final ExecutorService imageLoader=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private ImageView image;
    private FrameLayout root;
    private TextView message;
    private int index=0,loadToken=0;
    private float zoom=1f;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().setBackgroundDrawableResource(android.R.color.black);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ArrayList<String> incoming=getIntent().getStringArrayListExtra("photo_sequence");
        if(incoming!=null)for(String item:incoming)if(item!=null&&!item.trim().isEmpty())sequence.add(item);
        String initial=getIntent().getDataString();
        if(sequence.isEmpty()&&initial!=null)sequence.add(initial);
        if(sequence.isEmpty()){finish();return;}
        index=Math.max(0,Math.min(sequence.size()-1,getIntent().getIntExtra("photo_index",0)));
        root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
        image=new ImageView(this);image.setBackgroundColor(Color.BLACK);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(image,new FrameLayout.LayoutParams(-1,-1));
        message=new TextView(this);message.setTextColor(Color.WHITE);message.setTextSize(14);message.setGravity(Gravity.CENTER);
        message.setPadding(24,16,24,16);message.setText("Cargando fotografía…");
        FrameLayout.LayoutParams msgLp=new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER);
        root.addView(message,msgLp);
        setContentView(root);

        scaleDetector=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector detector){
                zoom=Math.max(1f,Math.min(5f,zoom*detector.getScaleFactor()));
                image.setScaleX(zoom);image.setScaleY(zoom);return true;
            }
        });
        gestureDetector=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                zoom=zoom>1.05f?1f:2.5f;image.setScaleX(zoom);image.setScaleY(zoom);return true;
            }
            @Override public boolean onFling(MotionEvent e1,MotionEvent e2,float velocityX,float velocityY){
                if(e1==null||e2==null||scaleDetector.isInProgress()||zoom>1.05f)return false;
                float dx=e2.getX()-e1.getX(),dy=e2.getY()-e1.getY();
                try{
                    if(Math.abs(dx)>100&&Math.abs(dx)>Math.abs(dy)*1.25f){
                        showPhoto(index+(dx<0?1:-1));return true;
                    }
                    if(Math.abs(dy)>110&&Math.abs(dy)>Math.abs(dx)*1.2f){
                        if(dy<0)showActions();else showInformation();
                        return true;
                    }
                }catch(Exception ex){showGestureError();}
                return false;
            }
        });
        image.setOnTouchListener((v,event)->{
            try{
                scaleDetector.onTouchEvent(event);
                gestureDetector.onTouchEvent(event);
            }catch(Exception ex){showGestureError();}
            return true;
        });
        showPhoto(index);
    }

    private void showPhoto(int next){
        if(next<0||next>=sequence.size()){
            Toast.makeText(this,next<0?"Primera fotografía":"Última fotografía",Toast.LENGTH_SHORT).show();return;
        }
        index=next;zoom=1f;image.setScaleX(1f);image.setScaleY(1f);
        image.setImageDrawable(null);message.setVisibility(View.VISIBLE);message.setText("Cargando fotografía…");
        final int token=++loadToken;final Uri uri;
        try{uri=Uri.parse(sequence.get(index));}
        catch(Exception e){message.setText("No se reconoce la dirección de esta fotografía.");return;}
        imageLoader.execute(()->{
            Bitmap bitmap=null;String error=null;
            try{
                if(Build.VERSION.SDK_INT>=29){
                    int w=Math.max(1200,getResources().getDisplayMetrics().widthPixels*2);
                    int h=Math.max(1600,getResources().getDisplayMetrics().heightPixels*2);
                    bitmap=getContentResolver().loadThumbnail(uri,new Size(w,h),null);
                }else{
                    try(InputStream in=getContentResolver().openInputStream(uri)){
                        if(in==null)throw new IllegalStateException("Archivo no disponible");
                        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                        BitmapFactory.decodeStream(in,null,bounds);
                        int target=Math.max(1600,Math.max(getResources().getDisplayMetrics().widthPixels,getResources().getDisplayMetrics().heightPixels)*2);
                        int sample=1;while(bounds.outWidth/sample>target*2||bounds.outHeight/sample>target*2)sample*=2;
                        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=sample;
                        try(InputStream second=getContentResolver().openInputStream(uri)){bitmap=BitmapFactory.decodeStream(second,null,opts);}
                    }
                }
                if(bitmap==null)error="Android no pudo decodificar esta fotografía.";
            }catch(Exception e){error=e.getClass().getSimpleName()+": "+(e.getMessage()==null?"No se pudo leer el archivo.":e.getMessage());}
            final Bitmap result=bitmap;final String failure=error;
            main.post(()->{
                if(isFinishing()||token!=loadToken){if(result!=null&&!result.isRecycled())result.recycle();return;}
                if(result!=null){image.setImageBitmap(result);message.setVisibility(View.GONE);}
                else{message.setVisibility(View.VISIBLE);message.setText("No se pudo abrir esta fotografía.\n"+(failure==null?"":failure));}
            });
        });
    }

    private void showActions(){
        PopupMenu menu=new PopupMenu(this,root);
        menu.getMenu().add("Compartir fotografía").setOnMenuItemClickListener(item->{sharePhoto();return true;});
        menu.getMenu().add("Información de fotografía").setOnMenuItemClickListener(item->{showInformation();return true;});
        menu.getMenu().add("Cerrar visor").setOnMenuItemClickListener(item->{finish();return true;});
        menu.show();
    }

    private void sharePhoto(){
        if(sequence.isEmpty())return;
        try{
            Uri uri=Uri.parse(sequence.get(index));
            Intent send=new Intent(Intent.ACTION_SEND);send.setType("image/*");
            send.putExtra(Intent.EXTRA_STREAM,uri);send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send,"Compartir fotografía"));
        }catch(Exception e){Toast.makeText(this,"No se pudo compartir la fotografía.",Toast.LENGTH_SHORT).show();}
    }

    private void showInformation(){
        if(sequence.isEmpty()||isFinishing())return;
        Uri uri=Uri.parse(sequence.get(index));String name=uri.getLastPathSegment();long size=-1;
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(c!=null&&c.moveToFirst()){
                int n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),s=c.getColumnIndex(OpenableColumns.SIZE);
                if(n>=0)name=c.getString(n);if(s>=0&&!c.isNull(s))size=c.getLong(s);
            }
        }catch(Exception ignored){}
        String details="Archivo: "+(name==null?"Desconocido":name);
        if(size>=0)details+="\nTamaño: "+android.text.format.Formatter.formatShortFileSize(this,size);
        details+="\nFotografía "+(index+1)+" de "+sequence.size();
        new AlertDialog.Builder(this).setTitle("Información").setMessage(details).setPositiveButton("Cerrar",null).show();
    }

    private void showGestureError(){
        Toast.makeText(this,"No se pudo completar ese gesto. La fotografía permanece abierta.",Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy(){
        loadToken++;imageLoader.shutdownNow();super.onDestroy();
    }
}

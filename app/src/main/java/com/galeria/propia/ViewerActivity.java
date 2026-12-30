package com.galeria.propia;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.Toast;
import java.util.ArrayList;

public class ViewerActivity extends Activity {
    private ImageView image;
    private final ArrayList<String> sequence=new ArrayList<>();
    private int index=0;
    private float downX,downY;
    private final Matrix matrix=new Matrix();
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
        if(incoming!=null)sequence.addAll(incoming);
        String initial=getIntent().getDataString();
        if(sequence.isEmpty()&&initial!=null)sequence.add(initial);
        index=Math.max(0,Math.min(sequence.size()-1,getIntent().getIntExtra("photo_index",0)));
        image=new ImageView(this);
        image.setBackgroundColor(Color.BLACK);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
        root.addView(image,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root);
        scaleDetector=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector detector){
                zoom=Math.max(1f,Math.min(6f,zoom*detector.getScaleFactor()));
                matrix.setScale(zoom,zoom,image.getWidth()/2f,image.getHeight()/2f);
                image.setImageMatrix(matrix);return true;
            }
        });
        gestureDetector=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){downX=e.getX();downY=e.getY();return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                zoom=zoom>1.05f?1f:2.5f;
                matrix.setScale(zoom,zoom,e.getX(),e.getY());image.setImageMatrix(matrix);return true;
            }
            @Override public boolean onFling(MotionEvent e1,MotionEvent e2,float velocityX,float velocityY){
                if(e1==null||e2==null)return false;
                float dx=e2.getX()-e1.getX(),dy=e2.getY()-e1.getY();
                if(zoom>1.05f)return false;
                if(Math.abs(dx)>90&&Math.abs(dx)>Math.abs(dy)*1.25f){showPhoto(index+(dx<0?1:-1));return true;}
                if(Math.abs(dy)>100&&Math.abs(dy)>Math.abs(dx)*1.2f){
                    if(dy<0)showActions();else showInformation();
                    return true;
                }
                return false;
            }
        });
        image.setOnTouchListener((v,event)->{
            scaleDetector.onTouchEvent(event);
            gestureDetector.onTouchEvent(event);
            return true;
        });
        showPhoto(index);
    }

    private void showPhoto(int next){
        if(next<0||next>=sequence.size()){
            Toast.makeText(this,next<0?"Primera fotografía":"Última fotografía",Toast.LENGTH_SHORT).show();return;
        }
        index=next;zoom=1f;matrix.reset();image.setImageMatrix(matrix);
        try{image.setImageURI(Uri.parse(sequence.get(index)));}
        catch(Exception e){image.setImageDrawable(null);Toast.makeText(this,"No se pudo abrir esta fotografía.",Toast.LENGTH_SHORT).show();}
    }

    private void showActions(){
        PopupMenu menu=new PopupMenu(this,image);
        menu.getMenu().add("Compartir fotografía").setOnMenuItemClickListener(item->{sharePhoto();return true;});
        menu.getMenu().add("Información de fotografía").setOnMenuItemClickListener(item->{showInformation();return true;});
        menu.getMenu().add("Cerrar visor").setOnMenuItemClickListener(item->{finish();return true;});
        menu.show();
    }

    private void sharePhoto(){
        if(sequence.isEmpty())return;
        Uri uri=Uri.parse(sequence.get(index));
        Intent send=new Intent(Intent.ACTION_SEND);send.setType("image/*");
        send.putExtra(Intent.EXTRA_STREAM,uri);send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivity(Intent.createChooser(send,"Compartir fotografía"));}
        catch(Exception e){Toast.makeText(this,"No se pudo compartir la fotografía.",Toast.LENGTH_SHORT).show();}
    }

    private void showInformation(){
        if(sequence.isEmpty())return;
        Uri uri=Uri.parse(sequence.get(index));
        String name=uri.getLastPathSegment();long size=-1;
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(c!=null&&c.moveToFirst()){
                int n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),s=c.getColumnIndex(OpenableColumns.SIZE);
                if(n>=0)name=c.getString(n);if(s>=0&&!c.isNull(s))size=c.getLong(s);
            }
        }catch(Exception ignored){}
        String message="Archivo: "+(name==null?"Desconocido":name);
        if(size>=0)message+="\nTamaño: "+android.text.format.Formatter.formatShortFileSize(this,size);
        message+="\nFotografía "+(index+1)+" de "+sequence.size();
        new AlertDialog.Builder(this).setTitle("Información").setMessage(message)
            .setPositiveButton("Cerrar",null).show();
    }

    @Override public void onBackPressed(){super.onBackPressed();}
}
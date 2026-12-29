package com.galeria.propia;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.HashSet;

public class MainActivity extends Activity {
    private final ArrayList<Uri> photos = new ArrayList<>();
    private final HashSet<Uri> selected = new HashSet<>();
    private GridView grid;
    private PhotoAdapter adapter;
    private TextView status;
    private int columns = 3;
    private static final int REQUEST = 41;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        buildUi();
        if (hasPermission()) loadPhotos();
        else requestPermissions(new String[]{permission()}, REQUEST);
    }

    private String permission() {
        if (Build.VERSION.SDK_INT >= 33) return Manifest.permission.READ_MEDIA_IMAGES;
        return Manifest.permission.READ_EXTERNAL_STORAGE;
    }
    private boolean hasPermission() {
        return Build.VERSION.SDK_INT >= 33
            ? checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            : checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }
    @Override public void onRequestPermissionsResult(int requestCode, String[] p, int[] results) {
        super.onRequestPermissionsResult(requestCode,p,results);
        if (requestCode == REQUEST && hasPermission()) loadPhotos();
        else Toast.makeText(this,"Se necesita permiso para mostrar fotografías",Toast.LENGTH_LONG).show();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xfff5f5f5);
        TextView title = new TextView(this);
        title.setText("Galería Propia");
        title.setTextSize(22);
        title.setTextColor(0xff202124);
        title.setPadding(16,16,16,8);
        root.addView(title);
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        String[] labels = {"Actualizar","Seleccionar todo","Compartir","Cancelar"};
        for (int i=0;i<labels.length;i++) {
            final int action=i;
            TextView b = new TextView(this);
            b.setText(labels[i]); b.setTextSize(12); b.setTextColor(0xff1557a0);
            b.setPadding(9,12,9,12);
            b.setOnClickListener(v -> {
                if(action==0) loadPhotos();
                if(action==1) { selected.clear(); selected.addAll(photos); updateStatus(); adapter.notifyDataSetChanged(); }
                if(action==2) shareSelected();
                if(action==3) { selected.clear(); updateStatus(); adapter.notifyDataSetChanged(); }
            });
            actions.addView(b);
        }
        root.addView(actions);
        status = new TextView(this);
        status.setTextColor(0xff444444); status.setPadding(16,4,16,8);
        root.addView(status);
        grid = new GridView(this);
        grid.setNumColumns(columns);
        grid.setVerticalSpacing(3); grid.setHorizontalSpacing(3);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter = new PhotoAdapter(); grid.setAdapter(adapter);
        root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        updateStatus();
    }

    private void loadPhotos() {
        photos.clear();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String[] projection = {MediaStore.Images.Media._ID};
        try (Cursor c = getContentResolver().query(collection,projection,null,null,MediaStore.Images.Media.DATE_ADDED+" DESC")) {
            if(c!=null) while(c.moveToNext()) photos.add(ContentUris.withAppendedId(collection,c.getLong(0)));
        } catch(Exception e) { Toast.makeText(this,"No se pudieron cargar las fotografías",Toast.LENGTH_LONG).show(); }
        selected.retainAll(photos);
        updateStatus(); adapter.notifyDataSetChanged();
    }

    private void updateStatus() {
        if(status!=null) status.setText(photos.size()+" fotografías · "+selected.size()+" seleccionada(s)");
    }
    private void shareSelected() {
        if(selected.isEmpty()) { Toast.makeText(this,"Mantén pulsada una foto para seleccionarla",Toast.LENGTH_SHORT).show(); return; }
        ArrayList<Uri> items = new ArrayList<>(selected);
        Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE);
        send.setType("image/*");
        send.putParcelableArrayListExtra(Intent.EXTRA_STREAM,items);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(send,"Compartir fotografías")); }
        catch(Exception e) { Toast.makeText(this,"No se pudo compartir",Toast.LENGTH_SHORT).show(); }
    }

    private class PhotoAdapter extends BaseAdapter {
        @Override public int getCount(){ return photos.size(); }
        @Override public Object getItem(int p){ return photos.get(p); }
        @Override public long getItemId(int p){ return p; }
        @Override public View getView(int p,View convert,ViewGroup parent) {
            FrameLayout cell = convert instanceof FrameLayout ? (FrameLayout)convert : new FrameLayout(MainActivity.this);
            ImageView image;
            if(cell.getChildCount()==0) {
                image=new ImageView(MainActivity.this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cell.addView(image,new FrameLayout.LayoutParams(-1,-1));
                TextView mark=new TextView(MainActivity.this);
                mark.setText("✓"); mark.setTextColor(-1); mark.setTextSize(20);
                mark.setGravity(Gravity.CENTER); mark.setBackgroundColor(0x990066cc);
                FrameLayout.LayoutParams mp=new FrameLayout.LayoutParams(42,42,Gravity.TOP|Gravity.RIGHT);
                cell.addView(mark,mp);
            }
            image=(ImageView)cell.getChildAt(0);
            Uri uri=photos.get(p);
            image.setImageURI(uri);
            View mark=cell.getChildAt(1);
            mark.setVisibility(selected.contains(uri)?View.VISIBLE:View.GONE);
            cell.setBackgroundColor(selected.contains(uri)?0xffbbdefb:0xffdddddd);
            cell.setOnLongClickListener(v->{ if(selected.contains(uri))selected.remove(uri);else selected.add(uri);updateStatus();notifyDataSetChanged();return true;});
            cell.setOnClickListener(v->{
                if(!selected.isEmpty()) { if(selected.contains(uri))selected.remove(uri);else selected.add(uri);updateStatus();notifyDataSetChanged(); }
                else { Intent i=new Intent(MainActivity.this,ViewerActivity.class);i.setData(uri);startActivity(i); }
            });
            int size=getResources().getDisplayMetrics().widthPixels/columns;
            cell.setLayoutParams(new GridView.LayoutParams(size,size));
            return cell;
        }
    }
}
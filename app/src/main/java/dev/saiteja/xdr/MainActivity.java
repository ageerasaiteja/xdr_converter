package dev.saiteja.xdr;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final int READ=10, LOCATION=11, WRITE=12, RESTORE=13, EXPORT=14;
    private static final int LIMIT=20, GREEN=0xff17654c, INK=0xff1b2922, MUTED=0xff5e6c64, BG=0xfff4f5f2;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(), thumbs=Executors.newFixedThreadPool(2);
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(14*1024*1024){
        protected int sizeOf(String k,Bitmap b){return b.getAllocationByteCount();}
    };
    private final ArrayList<Photo> photos=new ArrayList<>();
    private final LinkedHashSet<Uri> selected=new LinkedHashSet<>();
    private List<Photo> batch=Collections.emptyList();
    private TextView selectionLabel,status,strengthLabel;
    private Button convert,access,recovery,clear;
    private GridView grid; private ProgressBar progress;
    private Switch auto; private SeekBar strength;
    private GalleryAdapter adapter; private SafeReplace safe;
    private boolean busy=false; private File recoveryTarget;
    private boolean batchAuto; private double batchStrength;
    static class Photo { final Uri uri;final String name; Photo(Uri u,String n){uri=u;name=n;} }

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);safe=new SafeReplace(this);buildUI();
        if(saved!=null){String r=saved.getString("recovery");if(r!=null)recoveryTarget=new File(r);}
        loadPhotos();
    }
    @Override protected void onSaveInstanceState(Bundle b){
        if(recoveryTarget!=null)b.putString("recovery",recoveryTarget.getAbsolutePath());
        super.onSaveInstanceState(b);
    }
    private int dp(float x){return (int)(x*getResources().getDisplayMetrics().density+.5f);}
    private TextView text(String s,int sp,int color,boolean bold){
        TextView v=new TextView(this);v.setText(s);v.setTextSize(sp);v.setTextColor(color);
        if(bold)v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return v;
    }
    private GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private Button button(String s,boolean filled){
        Button b=new Button(this);b.setText(s);b.setTextSize(14);b.setAllCaps(false);b.setTextColor(filled?Color.WHITE:GREEN);
        b.setBackground(shape(filled?GREEN:0xffe2ece5,12));b.setPadding(dp(14),dp(8),dp(14),dp(8));return b;
    }
    private void buildUI(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BG);
        root.setPadding(dp(16),dp(12),dp(16),dp(12));
        root.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(dp(16)+i.left,dp(12)+i.top,dp(16)+i.right,dp(12)+i.bottom);return insets;
        });
        setContentView(root);
        root.addView(text("XDR Photo Converter",25,INK,true));
        root.addView(text("Select JPEG photos to convert in place.",14,MUTED,false));
        LinearLayout actions=new LinearLayout(this);actions.setPadding(0,dp(12),0,dp(8));
        access=button("Photo access",false);access.setOnClickListener(v->requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED},READ));
        recovery=button("Recovery",false);recovery.setOnClickListener(v->showRecovery());
        actions.addView(access,new LinearLayout.LayoutParams(0,dp(44),1));LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(0,dp(44),1);rp.leftMargin=dp(8);actions.addView(recovery,rp);root.addView(actions);
        LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);
        selectionLabel=text("0 selected",16,INK,true);line.addView(selectionLabel,new LinearLayout.LayoutParams(0,dp(40),1));clear=button("Clear",false);clear.setOnClickListener(v->{selected.clear();refreshSelection();});line.addView(clear,new LinearLayout.LayoutParams(dp(86),dp(38)));root.addView(line);
        grid=new GridView(this);grid.setNumColumns(3);grid.setHorizontalSpacing(dp(6));grid.setVerticalSpacing(dp(6));grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter=new GalleryAdapter();grid.setAdapter(adapter);
        root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout settings=new LinearLayout(this);settings.setOrientation(LinearLayout.VERTICAL);settings.setPadding(dp(12),dp(10),dp(12),dp(10));settings.setBackground(shape(Color.WHITE,14));
        auto=new Switch(this);auto.setText("Auto-correct bright, hazy photos");auto.setChecked(true);auto.setTextColor(INK);settings.addView(auto);
        strengthLabel=text("HDR intensity  ·  1.5 stops",14,INK,true);settings.addView(strengthLabel);
        strength=new SeekBar(this);strength.setMax(20);strength.setProgress(10);
        strength.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}
            public void onProgressChanged(SeekBar b,int p,boolean user){strengthLabel.setText(String.format(Locale.ROOT,"HDR intensity  ·  %.1f stops",getStrength()));}
        });settings.addView(strength);root.addView(settings);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setVisibility(View.GONE);root.addView(progress,new LinearLayout.LayoutParams(-1,dp(4)));
        status=text("",13,MUTED,false);status.setPadding(0,dp(6),0,dp(6));status.setMaxLines(3);root.addView(status);
        convert=button("Convert & replace",true);convert.setOnClickListener(v->confirmBatch());root.addView(convert,new LinearLayout.LayoutParams(-1,dp(52)));
        refreshSelection();
    }
    private double getStrength(){return .5+strength.getProgress()/10.0;}
    private boolean canRead(){return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED||checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED;}
    private boolean exactAccess(){return checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    private void loadPhotos(){
        if(busy)return;
        if(!canRead()){status.setText("Grant access to photos to select JPEGs.");return;}
        status.setText("Loading photos…");
        worker.execute(()->{
            ArrayList<Photo> found=new ArrayList<>();String error=null;
            try{
                for(String volume:MediaStore.getExternalVolumeNames(this)){
                    Uri collection=MediaStore.Images.Media.getContentUri(volume);
                    String[] cols={MediaStore.Images.Media._ID,MediaStore.Images.Media.DISPLAY_NAME};
                    try(Cursor c=getContentResolver().query(collection,cols,MediaStore.Images.Media.MIME_TYPE+"=?",
                            new String[]{"image/jpeg"},MediaStore.Images.Media.DATE_TAKEN+" DESC")){
                        if(c!=null)while(c.moveToNext()){
                            long id=c.getLong(0);String name=c.getString(1);
                            if(name!=null)found.add(new Photo(ContentUris.withAppendedId(collection,id),name));
                        }
                    }
                }
            }catch(Exception ex){error=ex.getMessage();}
            final String err=error;runOnUiThread(()->{
                if(isFinishing())return;photos.clear();photos.addAll(found);
                HashSet<Uri> available=new HashSet<>();for(Photo p:found)available.add(p.uri);selected.retainAll(available);
                cache.evictAll();refreshSelection();
                status.setText(err==null?(found.isEmpty()?"No accessible JPEG photos.":found.size()+" JPEG photos available"):("Could not list gallery: "+err));
            });
        });
    }
    private void refreshSelection(){
        selectionLabel.setText(selected.size()+" selected  /  "+LIMIT);
        convert.setEnabled(!busy&&!selected.isEmpty());convert.setAlpha(convert.isEnabled()?1f:.45f);
        clear.setEnabled(!busy&&!selected.isEmpty());access.setEnabled(!busy);recovery.setEnabled(!busy);
        auto.setEnabled(!busy);strength.setEnabled(!busy);recovery.setText("Recovery"+(safe.pending().length>0?" ("+safe.pending().length+")":""));
        adapter.notifyDataSetChanged();
    }
    private void toggle(Photo p){
        if(busy)return;
        if(!selected.remove(p.uri)){
            if(selected.size()==LIMIT){Toast.makeText(this,"Select up to "+LIMIT+" photos per batch",Toast.LENGTH_SHORT).show();return;}
            selected.add(p.uri);
        }
        refreshSelection();
    }
    private void confirmBatch(){
        if(busy||selected.isEmpty())return;
        if(safe.pending().length>0){new AlertDialog.Builder(this).setTitle("Recovery required").setMessage("Resolve any interrupted replacements before converting more photos.").setPositiveButton("Recovery",(d,w)->showRecovery()).setNegativeButton("Cancel",null).show();return;}
        if(!exactAccess()){
            new AlertDialog.Builder(this).setTitle("Permission for original files")
                .setMessage("Android may redact embedded GPS data from photo reads. Allow photo location metadata access so the app can back up the unmodified original. No location tracking or uploads are performed.")
                .setPositiveButton("Continue",(d,w)->requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION},LOCATION)).setNegativeButton("Cancel",null).show();
            return;
        }
        ArrayList<Photo> chosen=new ArrayList<>();for(Photo p:photos)if(selected.contains(p.uri))chosen.add(p);
        if(chosen.isEmpty())return;
        new AlertDialog.Builder(this).setTitle("Replace "+chosen.size()+" selected JPEGs?")
            .setMessage("Existing HDR photos will be skipped. Each normal photo will be backed up privately, converted, checked, then overwritten with the same filename. Verified success removes the private backup. This is not reversible after successful replacement. Android will ask you to allow editing.")
            .setPositiveButton("Convert & replace",(d,w)->{
                batch=chosen;batchAuto=auto.isChecked();batchStrength=getStrength();
                ArrayList<Uri> uris=new ArrayList<>();for(Photo p:batch)uris.add(p.uri);
                requestWrite(uris,WRITE);
            }).setNegativeButton("Cancel",null).show();
    }
    private void requestWrite(Collection<Uri> uris,int request){
        try {
            setBusy(true);
            PendingIntent p=MediaStore.createWriteRequest(getContentResolver(),uris);
            startIntentSenderForResult(p.getIntentSender(),request,null,0,0,0);
        }catch(Exception ex){setBusy(false);status.setText("Permission request failed: "+ex.getMessage());}
    }
    @Override public void onRequestPermissionsResult(int req,String[] permissions,int[] result){
        super.onRequestPermissionsResult(req,permissions,result);
        if(req==READ)loadPhotos();
        if(req==LOCATION){if(exactAccess())confirmBatch();else status.setText("Original-file permission denied. No files changed.");}
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req==WRITE){if(result==RESULT_OK&&!batch.isEmpty())runBatch();else{setBusy(false);status.setText("No files changed.");}}
        if(req==RESTORE){if(result==RESULT_OK&&recoveryTarget!=null)runRecovery(false,null);else setBusy(false);}
        if(req==EXPORT){if(result==RESULT_OK&&data!=null&&data.getData()!=null&&recoveryTarget!=null)runRecovery(true,data.getData());else setBusy(false);}
    }
    private void setBusy(boolean value){
        busy=value;getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(!value)getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        refreshSelection();
    }
    private void runBatch(){
        final List<Photo> list=new ArrayList<>(batch);
        progress.setMax(list.size());progress.setProgress(0);progress.setVisibility(View.VISIBLE);
        worker.execute(()->{
            int converted=0,skipped=0,failed=0;ArrayList<String> problems=new ArrayList<>();
            for(int i=0;i<list.size();i++){
                Photo p=list.get(i);final int index=i;runOnUiThread(()->status.setText("Processing "+(index+1)+"/"+list.size()+" · "+p.name));
                try{safe.convert(p.uri,p.name,batchAuto,batchStrength);converted++;}
                catch(PhotoProcessor.AlreadyHdr ex){skipped++;}
                catch(Exception|OutOfMemoryError ex){failed++;problems.add(p.name+": "+(ex.getMessage()==null?ex.getClass().getSimpleName():ex.getMessage()));}
                final int done=i+1;runOnUiThread(()->progress.setProgress(done));
                if(safe.pending().length>0){problems.add("Stopped to protect originals. Open Recovery.");break;}
            }
            final String summary=converted+" converted · "+skipped+" already HDR · "+failed+" failed · "+(list.size()-converted-skipped-failed)+" not processed";
            runOnUiThread(()->{
                setBusy(false);selected.clear();cache.evictAll();refreshSelection();progress.setVisibility(View.GONE);status.setText(summary);
                new AlertDialog.Builder(this).setTitle("Batch complete").setMessage(summary+(problems.isEmpty()?"":"\n\n"+String.join("\n",problems))).setPositiveButton("Done",null).show();
            });
        });
    }
    private void showRecovery(){
        File[] records=safe.pending();
        if(records.length==0){new AlertDialog.Builder(this).setTitle("Recovery").setMessage("No interrupted replacements. Successfully verified replacements do not keep a backup.").setPositiveButton("OK",null).show();return;}
        String[] labels=new String[records.length];
        for(int i=0;i<records.length;i++){try{labels[i]=safe.record(records[i]).getString("name");}catch(Exception ex){labels[i]="Unresolved backup "+(i+1);}}
        new AlertDialog.Builder(this).setTitle("Recover original photo").setItems(labels,(d,i)->{
            recoveryTarget=records[i];
            new AlertDialog.Builder(this).setTitle(labels[i]).setMessage("Restore the original in its existing gallery entry, or export it as a JPEG first. Do not uninstall the app while recovery is pending.")
                .setPositiveButton("Restore",(x,y)->{
                    try{if(!exactAccess())throw new Exception("Grant photo access and original-file permission first.");Uri u=Uri.parse(safe.record(recoveryTarget).getString("uri"));requestWrite(Collections.singletonList(u),RESTORE);}
                    catch(Exception ex){status.setText(ex.getMessage());if(!exactAccess())requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION},LOCATION);}
                })
                .setNeutralButton("Export copy",(x,y)->{Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("image/jpeg").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,labels[i]);setBusy(true);startActivityForResult(intent,EXPORT);})
                .setNegativeButton("Cancel",null).show();
        }).setNegativeButton("Close",null).show();
    }
    private void runRecovery(boolean export,Uri result){
        File target=recoveryTarget;worker.execute(()->{
            String s;try{if(export){safe.export(target,result);s="Original exported; recovery remains available.";}else{safe.restore(target);s="Original restored and verified.";}}catch(Exception ex){s="Recovery unsuccessful. Original backup retained: "+ex.getMessage();}
            String finalS=s;runOnUiThread(()->{setBusy(false);cache.evictAll();refreshSelection();status.setText(finalS);new AlertDialog.Builder(this).setTitle("Recovery result").setMessage(finalS).setPositiveButton("OK",null).show();});
        });
    }
    private final class GalleryAdapter extends BaseAdapter {
        public int getCount(){return photos.size();}
        public Object getItem(int pos){return photos.get(pos);}
        public long getItemId(int pos){return pos;}
        public View getView(int position,View convertView, android.view.ViewGroup parent){
            Photo p=photos.get(position);FrameLayout tile;ImageView img;TextView mark,name;
            if(convertView==null){
                tile=new FrameLayout(MainActivity.this);tile.setLayoutParams(new AbsListView.LayoutParams(-1,dp(148)));tile.setBackground(shape(0xffdde4de,8));tile.setClipToOutline(true);
                img=new ImageView(MainActivity.this);img.setId(101);img.setScaleType(ImageView.ScaleType.CENTER_CROP);tile.addView(img,new FrameLayout.LayoutParams(-1,-1));
                mark=text("",18,Color.WHITE,true);mark.setId(102);mark.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams ml=new FrameLayout.LayoutParams(dp(28),dp(28),Gravity.TOP|Gravity.END);ml.setMargins(dp(5),dp(5),dp(5),dp(5));tile.addView(mark,ml);
                name=text("",10,Color.WHITE,false);name.setId(103);name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);name.setBackgroundColor(0x99000000);name.setPadding(dp(4),dp(4),dp(4),dp(4));tile.addView(name,new FrameLayout.LayoutParams(-1,dp(25),Gravity.BOTTOM));
            }else{tile=(FrameLayout)convertView;img=tile.findViewById(101);mark=tile.findViewById(102);name=tile.findViewById(103);}
            boolean checked=selected.contains(p.uri);mark.setText(checked?"✓":"○");mark.setBackground(shape(checked?GREEN:0x99000000,20));name.setText(p.name);
            tile.setContentDescription(p.name+(checked?", selected":", not selected"));tile.setOnClickListener(v->toggle(p));
            String key=p.uri.toString();img.setTag(key);Bitmap cached=cache.get(key);img.setImageBitmap(cached);
            if(cached==null){final ImageView target=img;thumbs.execute(()->{
                try{Bitmap b=getContentResolver().loadThumbnail(p.uri,new Size(dp(160),dp(180)),null);cache.put(key,b);runOnUiThread(()->{if(key.equals(target.getTag()))target.setImageBitmap(b);});}catch(Exception ignored){}
            });}
            return tile;
        }
    }
}

package dev.saiteja.xdr;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import dev.saiteja.xdr.LocalPhotos.Album;
import dev.saiteja.xdr.PhotoSelection.Photo;
import static dev.saiteja.xdr.PhotoSelection.LIMIT;
import android.util.LruCache;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final int READ=10, WRITE=12, RESTORE=13, EXPORT=14, PICK=15;
    private static final int CONVERT_ACCESS=16, RESTORE_ACCESS=17;
    private static final int GREEN=0xff17654c, INK=0xff1b2922, MUTED=0xff5e6c64, BG=0xfff4f5f2;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(), thumbs=Executors.newFixedThreadPool(2);
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(14*1024*1024){
        protected int sizeOf(String k,Bitmap b){return b.getAllocationByteCount();}
    };
    private final PhotoSelection selected = new PhotoSelection();
    private LocalPhotos localPhotos;
    private AppUpdates updates;
    private List<Photo> batch=Collections.emptyList();
    private TextView selectionLabel,status,strengthLabel;
    private Button convert,access,albums,recovery,clear,checkUpdates;
    private GridView grid; private ProgressBar progress;
    private Switch auto; private SeekBar strength;
    private GalleryAdapter adapter; private SafeReplace safe;
    private boolean busy=false; private File recoveryTarget;
    private boolean batchAuto; private double batchStrength;

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        safe = new SafeReplace(this);
        localPhotos = new LocalPhotos(this);
        updates = new AppUpdates(this);
        buildUI();
        if(saved!=null){String r=saved.getString("recovery");if(r!=null)recoveryTarget=new File(r);}
        if(saved!=null){
            ArrayList<String> uris=saved.getStringArrayList("selectedUris");
            ArrayList<String> names=saved.getStringArrayList("selectedNames");
            ArrayList<String> previews=saved.getStringArrayList("selectedPreviews");
            if(uris!=null && names!=null && previews!=null
                    && uris.size()==names.size() && uris.size()==previews.size()){
                for(int i=0;i<uris.size() && i<LIMIT;i++){
                    selected.add(new Photo(uris.get(i),names.get(i),previews.get(i)));
                }
            }
            auto.setChecked(saved.getBoolean("auto",true));strength.setProgress(saved.getInt("strength",10));
        }
        selectionChanged();
    }
    @Override protected void onSaveInstanceState(Bundle b){
        if(recoveryTarget!=null)b.putString("recovery",recoveryTarget.getAbsolutePath());
        ArrayList<String> uris=new ArrayList<>(),names=new ArrayList<>(),previews=new ArrayList<>();
        for(Photo p:selected.photos()){
            uris.add(p.imageUri());
            names.add(p.name());
            previews.add(p.previewUri());
        }
        b.putStringArrayList("selectedPreviews",previews);
        b.putStringArrayList("selectedUris",uris);b.putStringArrayList("selectedNames",names);
        b.putBoolean("auto",auto.isChecked());b.putInt("strength",strength.getProgress());
        super.onSaveInstanceState(b);
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused && updates!=null && !busy)updates.onFocus();
    }
    @Override protected void onDestroy(){
        updates.close();
        thumbs.shutdownNow();
        worker.shutdown();
        super.onDestroy();
    }
    boolean canUpdate(){
        return !busy && !isFinishing() && !isDestroyed() && hasWindowFocus() && safe.pending().length==0;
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
        LinearLayout heading=new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(text("XDR Photo Converter",22,INK,true),new LinearLayout.LayoutParams(0,-2,1));
        checkUpdates=button("Updates",false);
        checkUpdates.setPadding(dp(8),0,dp(8),0);
        checkUpdates.setOnClickListener(v->updates.checkManually());
        heading.addView(checkUpdates,new LinearLayout.LayoutParams(-2,dp(48)));
        root.addView(heading);
        LinearLayout actions=new LinearLayout(this);actions.setPadding(0,dp(8),0,dp(4));
        access=button("Select photos",true);access.setOnClickListener(v->openSystemPicker());
        albums=button("Browse albums",false);albums.setOnClickListener(v->openAlbums());
        recovery=button("Recovery",false);recovery.setOnClickListener(v->showRecovery());
        actions.addView(access,new LinearLayout.LayoutParams(0,dp(48),1));LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(0,dp(48),1);rp.leftMargin=dp(8);actions.addView(albums,rp);root.addView(actions);
        LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);
        selectionLabel=text("",15,INK,true);
        line.addView(selectionLabel,new LinearLayout.LayoutParams(0,-2,1));
        clear=button("Clear",false);
        clear.setOnClickListener(v->{selected.clear();selectionChanged();});
        clear.setPadding(dp(8),0,dp(8),0);
        clear.setMinWidth(dp(56));
        line.addView(clear,new LinearLayout.LayoutParams(-2,dp(48)));
        LinearLayout.LayoutParams rec=new LinearLayout.LayoutParams(-2,dp(48));
        rec.leftMargin=dp(6);
        line.addView(recovery,rec);
        line.setPadding(0,0,0,dp(6));
        root.addView(line);
        grid=new GridView(this);grid.setNumColumns(3);grid.setHorizontalSpacing(dp(6));grid.setVerticalSpacing(dp(6));grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter=new GalleryAdapter(selected.photos(),null,this::removePhoto);grid.setAdapter(adapter);
        FrameLayout previewArea=new FrameLayout(this);
        previewArea.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout empty=new LinearLayout(this);empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER);empty.setPadding(dp(28),dp(16),dp(28),dp(16));
        TextView icon=text("＋",42,GREEN,true);icon.setGravity(Gravity.CENTER);empty.addView(icon);
        TextView headline=text("No photos selected",20,INK,true);headline.setGravity(Gravity.CENTER);empty.addView(headline);
        TextView hint=text("Choose up to "+LIMIT+" JPEGs from your albums or folders.",14,MUTED,false);
        hint.setGravity(Gravity.CENTER);hint.setPadding(0,dp(8),0,dp(4));empty.addView(hint);
        empty.setOnClickListener(v->openSystemPicker());
        previewArea.addView(empty,new FrameLayout.LayoutParams(-1,-1));grid.setEmptyView(empty);
        root.addView(previewArea,new LinearLayout.LayoutParams(-1,0,1));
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
        convert=button("Convert to HDR",true);convert.setOnClickListener(v->confirmBatch());root.addView(convert,new LinearLayout.LayoutParams(-1,dp(52)));
    }
    private double getStrength(){return .5+strength.getProgress()/10.0;}
    private boolean canRead(){return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED||checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED;}
    private boolean hasOriginalAccess(){
        return canRead() && checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestOriginalAccess(int request){
        // A document picker grant covers the chosen URI, but does not grant
        // the runtime photo permissions needed for an unredacted MediaStore read.
        new AlertDialog.Builder(this)
                .setTitle("Allow access to original photos")
                .setMessage("Android needs photo access to preserve embedded location data. If you choose selected photos, include the photos you want to edit or restore.")
                .setPositiveButton("Continue",(dialog,which)->requestPermissions(new String[]{
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                        Manifest.permission.ACCESS_MEDIA_LOCATION
                },request))
                .setNegativeButton("Cancel",null)
                .show();
    }

    private void originalAccessResult(int request, boolean fromSettings){
        if(hasOriginalAccess()){
            if(request==RESTORE_ACCESS)requestRestore();
            else confirmBatch();
            return;
        }
        status.setText(request==RESTORE_ACCESS ? "Recovery backup retained." : "No photos changed.");
        if(fromSettings)return;
        new AlertDialog.Builder(this)
                .setTitle("Photo access needed")
                .setMessage("In App settings, open Permissions and allow Photos and videos. Include the photos you selected. If Android offers a separate option for photo location data, allow it too.")
                .setPositiveButton("App settings",(dialog,which)->{
                    Intent settings=new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package",getPackageName(),null));
                    try{
                        startActivityForResult(settings,request);
                    }catch(ActivityNotFoundException ex){
                        status.setText("Open Settings and check XDR Photo Converter permissions.");
                    }
                })
                .setNegativeButton("Cancel",null)
                .show();
    }
    // The standard Android photo picker returns read-only picker URIs. Use the
    // system OPEN_DOCUMENT picker instead so selected local JPEGs can resolve to
    // actual MediaStore entries, which are required for safe in-place replacement.
    private void openSystemPicker(){
        if(busy)return;
        if(selected.isFull()){
            status.setText("Remove a photo to add another.");
            return;
        }
        try{
            Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/jpeg");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
            intent.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent,PICK);
        }catch(ActivityNotFoundException ex){openAlbums();}
    }
    private void receivePickedPhotos(Intent data){
        if(data==null)return;
        LinkedHashSet<Uri> uris=new LinkedHashSet<>();
        ClipData clip=data.getClipData();
        if(clip!=null){
            for(int i=0;i<clip.getItemCount();i++){
                Uri uri=clip.getItemAt(i).getUri();
                if(uri!=null)uris.add(uri);
            }
        }
        if(data.getData()!=null)uris.add(data.getData());
        if(uris.isEmpty())return;
        PhotoSelection draft=selected.copy();
        int before=selected.size();
        setBusy(true);
        status.setText("Checking selected photos…");
        worker.execute(()->{
            int unsupported=0,over=0,duplicates=0;
            Set<String> volumes;
            try{volumes=MediaStore.getExternalVolumeNames(this);}
            catch(RuntimeException ex){volumes=Collections.emptySet();}
            for(Uri uri:uris){
                if(draft.isFull()){over++;continue;}
                try{
                    Photo photo=localPhotos.resolve(uri,volumes);
                    if(draft.add(photo)==PhotoSelection.Result.DUPLICATE)duplicates++;
                }catch(Exception ex){unsupported++;}
            }
            StringBuilder summary=new StringBuilder().append(draft.size()-before).append(" added");
            if(duplicates>0)summary.append(" · ").append(duplicates).append(" already selected");
            if(over>0)summary.append(" · ").append(over).append(" over batch limit");
            if(unsupported>0)summary.append(" · ").append(unsupported).append(" unavailable");
            boolean warn=unsupported>0;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                selected.replaceWith(draft);
                setBusy(false);
                status.setText(summary);
                if(warn)new AlertDialog.Builder(this).setTitle("Some photos were unavailable")
                    .setMessage("Choose local JPEGs from Images or internal storage. You can also use Browse albums to select editable gallery photos. No originals were changed.")
                    .setPositiveButton("OK",null).show();
            });
        });
    }
    private void requestAlbumAccess(){
        requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED},READ);
    }
    private void openAlbums(){
        if(busy)return;
        if(!canRead()){requestAlbumAccess();return;}
        setBusy(true);
        status.setText("Loading albums…");
        worker.execute(()->{
            try{
                List<Album> albums=localPhotos.albums();
                runOnUiThread(()->{
                    if(isFinishing()||isDestroyed())return;
                    setBusy(false);
                    showAlbumList(albums);
                });
            }catch(Exception ex){albumError();}
        });
    }
    private void albumError(){
        runOnUiThread(()->{
            if(isFinishing()||isDestroyed())return;
            setBusy(false);
            status.setText("Could not read this album. Try Select photos or check gallery access.");
        });
    }
    private void showAlbumList(List<Album> list){
        status.setText("");
        AlertDialog.Builder dialog=new AlertDialog.Builder(this)
            .setNegativeButton("Cancel",null)
            .setNeutralButton("Change access",(d,w)->requestAlbumAccess());
        if(list.isEmpty()){
            dialog.setTitle("No accessible JPEG albums")
                .setMessage("Allow more photos or choose local JPEGs using Select photos.").show();
            return;
        }
        ArrayAdapter<Album> rows=new ArrayAdapter<>(this,android.R.layout.simple_list_item_2,android.R.id.text1,list){
            @Override public View getView(int position,View recycled,ViewGroup parent){
                View row=super.getView(position,recycled,parent);
                Album album=getItem(position);
                TextView title=row.findViewById(android.R.id.text1);
                TextView path=row.findViewById(android.R.id.text2);
                title.setText(album.name+"  ("+album.count+")");
                path.setText(album.location());
                return row;
            }
        };
        dialog.setTitle("Albums and folders").setAdapter(rows,(d,i)->openAlbum(list,list.get(i))).show();
    }
    private void openAlbum(List<Album> list,Album album){
        setBusy(true);
        status.setText("Loading photos…");
        worker.execute(()->{
            try{
                List<Photo> items=localPhotos.load(album);
                runOnUiThread(()->{
                    if(isFinishing()||isDestroyed())return;
                    setBusy(false);
                    status.setText("");
                    if(items.isEmpty())status.setText("No accessible JPEGs in this album.");
                    else showAlbum(list,album,items);
                });
            }catch(Exception ex){albumError();}
        });
    }
    private void showAlbum(List<Album> list,Album album,List<Photo> items){
        PhotoSelection draft=selected.copy();
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12),dp(4),dp(12),dp(4));
        TextView count=text(draft.size()+" / "+LIMIT+" selected",14,MUTED,true);
        content.addView(count);
        GridView tiles=new GridView(this);
        tiles.setNumColumns(3);
        tiles.setHorizontalSpacing(dp(5));
        tiles.setVerticalSpacing(dp(5));
        tiles.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        tiles.setAdapter(new GalleryAdapter(items,draft,p->{
            if(!draft.remove(p) && draft.add(p)==PhotoSelection.Result.FULL){
                Toast.makeText(this,"Maximum "+LIMIT+" photos per batch",Toast.LENGTH_SHORT).show();
                return;
            }
            count.setText(draft.size()+" / "+LIMIT+" selected");
            tiles.invalidateViews();
        }));
        int height=Math.min(dp(480),getResources().getDisplayMetrics().heightPixels/2);
        content.addView(tiles,new LinearLayout.LayoutParams(-1,height));
        new AlertDialog.Builder(this).setTitle(album.name).setView(content)
            .setPositiveButton("Done",(d,w)->applySelection(draft))
            .setNeutralButton("Add & browse",(d,w)->{applySelection(draft);showAlbumList(list);})
            .setNegativeButton("Cancel",null).show();
    }
    private void applySelection(PhotoSelection draft){
        selected.replaceWith(draft);
        selectionChanged();
    }
    private void selectionChanged(){
        refreshSelection();
        status.setText(selected.isEmpty()?"":"Tap a preview to remove it from the selection.");
    }
    private void refreshSelection(){
        selectionLabel.setText(selected.size()+" / "+LIMIT+" selected");
        convert.setEnabled(!busy&&!selected.isEmpty());
        convert.setAlpha(convert.isEnabled()?1f:.45f);
        clear.setEnabled(!busy&&!selected.isEmpty());
        access.setEnabled(!busy&&!selected.isFull());
        albums.setEnabled(!busy);
        recovery.setEnabled(!busy);
        checkUpdates.setEnabled(!busy);
        auto.setEnabled(!busy);
        strength.setEnabled(!busy);
        int backups=safe.backups().length;
        recovery.setText("Recovery"+(backups>0?" ("+backups+")":""));
        adapter.notifyDataSetChanged();
    }
    private void removePhoto(Photo photo){
        if(busy)return;
        selected.remove(photo);
        selectionChanged();
    }
    private void confirmBatch(){
        if(busy||selected.isEmpty())return;
        if(safe.pending().length>0){new AlertDialog.Builder(this).setTitle("Recovery required").setMessage("Resolve any interrupted replacements before converting more photos.").setPositiveButton("Recovery",(d,w)->showRecovery()).setNegativeButton("Cancel",null).show();return;}
        if(!hasOriginalAccess()){
            requestOriginalAccess(CONVERT_ACCESS);
            return;
        }
        new AlertDialog.Builder(this).setTitle("Convert "+selected.size()+" selected JPEGs?")
            .setMessage("Save HDR copies in "+SafeReplace.ALBUM+" and keep the originals. Existing HDR photos will be skipped.")
            .setPositiveButton("Save HDR copies",(d,w)->{
                prepareBatch();
                setBusy(true);
                runBatch(false);
            })
            .setNeutralButton("Replace originals",(d,w)->confirmReplacement())
            .setNegativeButton("Cancel",null).show();
    }
    private void prepareBatch(){
        batch=new ArrayList<>(selected.photos());
        batchAuto=auto.isChecked();
        batchStrength=getStrength();
    }
    private void confirmReplacement(){
        new AlertDialog.Builder(this).setTitle("Overwrite the selected photos?")
            .setMessage("This edits the original files in place. Recovery keeps a backup of each original. Large batches may use several GB of storage. If a photo disappears, use Recovery to export the original.")
            .setPositiveButton("Replace originals",(d,w)->{
                prepareBatch();
                ArrayList<Uri> uris=new ArrayList<>();
                for(Photo photo:batch)uris.add(Uri.parse(photo.imageUri()));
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
        if(req==READ){if(canRead())openAlbums();else status.setText("Gallery access not granted. You can still use Select photos.");}
        if(req==CONVERT_ACCESS || req==RESTORE_ACCESS)originalAccessResult(req,false);
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req==CONVERT_ACCESS || req==RESTORE_ACCESS){
            originalAccessResult(req,true);
            return;
        }
        if(req==AppUpdates.INSTALL_ACCESS){updates.installAccessResult();return;}
        if(req==PICK){if(result==RESULT_OK)receivePickedPhotos(data);return;}
        if(req==WRITE){if(result==RESULT_OK&&!batch.isEmpty())runBatch(true);else{batch=Collections.emptyList();setBusy(false);status.setText("No files changed.");}}
        if(req==RESTORE){if(result==RESULT_OK&&recoveryTarget!=null)runRecovery(false,null);else setBusy(false);}
        if(req==EXPORT){if(result==RESULT_OK&&data!=null&&data.getData()!=null&&recoveryTarget!=null)runRecovery(true,data.getData());else setBusy(false);}
    }
    void setBusy(boolean value){
        busy=value;getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(!value)getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        refreshSelection();
    }
    private void runBatch(boolean replace){
        final List<Photo> list=batch;
        batch=Collections.emptyList();
        progress.setMax(list.size());progress.setProgress(0);progress.setVisibility(View.VISIBLE);
        worker.execute(()->{
            int converted=0,skipped=0,failed=0;
            ArrayList<String> problems=new ArrayList<>(),savedNames=new ArrayList<>();
            for(int i=0;i<list.size();i++){
                Photo p=list.get(i);final int index=i;runOnUiThread(()->status.setText("Processing "+(index+1)+"/"+list.size()+" · "+p.name()));
                try{
                    String name=safe.convert(Uri.parse(p.imageUri()),p.name(),batchAuto,batchStrength,replace);
                    savedNames.add(name);
                    converted++;
                }
                catch(PhotoProcessor.AlreadyHdr ex){skipped++;}
                catch(Exception|OutOfMemoryError ex){failed++;problems.add(p.name()+": "+(ex.getMessage()==null?ex.getClass().getSimpleName():ex.getMessage()));}
                final int done=i+1;runOnUiThread(()->progress.setProgress(done));
                if(safe.pending().length>0){problems.add("Stopped to protect originals. Open Recovery.");break;}
            }
            final String summary=converted+(replace?" replaced":" saved")+" · "+skipped+" already HDR · "+failed+" failed · "+(list.size()-converted-skipped-failed)+" not processed";
            StringBuilder details=new StringBuilder(summary);
            if(!savedNames.isEmpty()){
                details.append(replace?"\n\nOriginals saved in Recovery.":"\n\nSaved in "+SafeReplace.ALBUM+"\n"+String.join("\n",savedNames));
            }
            if(!problems.isEmpty())details.append("\n\n").append(String.join("\n",problems));
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                selected.clear();cache.evictAll();setBusy(false);progress.setVisibility(View.GONE);status.setText(summary);
                new AlertDialog.Builder(this).setTitle("Batch complete").setMessage(details).setPositiveButton("Done",null).show();
            });
        });
    }
    private void showRecovery(){
        File[] records=safe.backups();
        if(records.length==0){new AlertDialog.Builder(this).setTitle("Recovery").setMessage("No original backups saved. Replacing a photo keeps its original here.").setPositiveButton("OK",null).show();return;}
        String[] labels=new String[records.length];
        for(int i=0;i<records.length;i++){
            try{
                String name=safe.record(records[i]).getString("name");
                labels[i]=safe.isSaved(records[i])?name:"Needs recovery · "+name;
            }catch(Exception ex){labels[i]="Unresolved backup "+(i+1);}
        }
        new AlertDialog.Builder(this).setTitle("Original backups").setItems(labels,(d,i)->{
            recoveryTarget=records[i];
            String[] actions=safe.isSaved(recoveryTarget)
                    ?new String[]{"Export original","Restore in place","Remove backup"}
                    :new String[]{"Export original","Restore in place"};
            new AlertDialog.Builder(this).setTitle(labels[i])
                    .setItems(actions,(x,action)->{
                        if(action==0)exportOriginal();
                        else if(action==1)requestRestore();
                        else confirmDiscard(recoveryTarget);
                    }).setNegativeButton("Cancel",null).show();
        }).setNegativeButton("Close",null).show();
    }
    private void exportOriginal(){
        try{
            String name=safe.record(recoveryTarget).getString("name");
            Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("image/jpeg")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,name);
            setBusy(true);
            startActivityForResult(intent,EXPORT);
        }catch(Exception ex){
            setBusy(false);
            status.setText("Could not open the export dialog. Backup retained.");
        }
    }
    private void confirmDiscard(File file){
        new AlertDialog.Builder(this).setTitle("Remove the private backup?")
                .setMessage("Check the photo in your gallery first. Removing this backup permanently deletes the saved original from Recovery.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Remove backup",(d,w)->{
                    try{
                        safe.discardSaved(file);
                        refreshSelection();
                        status.setText("Backup removed.");
                    }catch(Exception ex){status.setText("Could not remove backup.");}
                }).show();
    }
    private void requestRestore(){
        if(recoveryTarget==null)return;
        if(!hasOriginalAccess()){
            requestOriginalAccess(RESTORE_ACCESS);
            return;
        }
        try{
            Uri uri=Uri.parse(safe.record(recoveryTarget).getString("uri"));
            requestWrite(Collections.singletonList(uri),RESTORE);
        }catch(Exception ex){status.setText("Could not access the gallery entry. Use Recovery → Export original.");}
    }
    private void runRecovery(boolean export,Uri result){
        File target=recoveryTarget;worker.execute(()->{
            String s;try{if(export){safe.export(target,result);s="Original exported; recovery remains available.";}else{safe.restore(target);s="Original restored and verified.";}}catch(Exception ex){s="Recovery unsuccessful. Original backup retained. "+ex.getMessage()+(export?"":"\nTry Export original.");}
            String finalS=s;runOnUiThread(()->{if(isFinishing()||isDestroyed())return;setBusy(false);cache.evictAll();refreshSelection();status.setText(finalS);new AlertDialog.Builder(this).setTitle("Recovery result").setMessage(finalS).setPositiveButton("OK",null).show();});
        });
    }
    private interface PhotoClick { void onClick(Photo p); }
    private final class GalleryAdapter extends BaseAdapter {
        private final List<Photo> items;private final PhotoSelection draft;private final PhotoClick listener;
        GalleryAdapter(List<Photo> items,PhotoSelection draft,PhotoClick listener){
            this.items=items;
            this.draft=draft;
            this.listener=listener;
        }
        public int getCount(){return items.size();}
        public Object getItem(int pos){return items.get(pos);}
        public long getItemId(int pos){return pos;}
        public View getView(int position,View convertView, android.view.ViewGroup parent){
            Photo p=items.get(position);FrameLayout tile;ImageView img;TextView mark,name;
            if(convertView==null){
                tile=new FrameLayout(MainActivity.this);tile.setLayoutParams(new AbsListView.LayoutParams(-1,dp(148)));tile.setBackground(shape(0xffdde4de,8));tile.setClipToOutline(true);
                img=new ImageView(MainActivity.this);img.setId(101);img.setScaleType(ImageView.ScaleType.CENTER_CROP);tile.addView(img,new FrameLayout.LayoutParams(-1,-1));
                mark=text("",18,Color.WHITE,true);mark.setId(102);mark.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams ml=new FrameLayout.LayoutParams(dp(28),dp(28),Gravity.TOP|Gravity.END);ml.setMargins(dp(5),dp(5),dp(5),dp(5));tile.addView(mark,ml);
                name=text("",10,Color.WHITE,false);name.setId(103);name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);name.setBackgroundColor(0x99000000);name.setPadding(dp(4),dp(4),dp(4),dp(4));tile.addView(name,new FrameLayout.LayoutParams(-1,dp(25),Gravity.BOTTOM));
            }else{tile=(FrameLayout)convertView;img=tile.findViewById(101);mark=tile.findViewById(102);name=tile.findViewById(103);}
            boolean preview=draft==null;
            boolean checked=!preview&&draft.contains(p);
            mark.setText(preview?"×":checked?"✓":"○");
            mark.setBackground(shape(checked?GREEN:0xbb15241e,20));
            name.setText(p.name());
            tile.setContentDescription(preview?"Remove "+p.name()+" from selection":p.name()+(checked?", selected":", not selected"));
            tile.setOnClickListener(v->listener.onClick(p));
            String key=p.imageUri();
            img.setTag(key);
            Bitmap cached=cache.get(key);
            img.setImageBitmap(cached);
            if(cached==null && !thumbs.isShutdown()){
                final ImageView target=img;
                thumbs.execute(()->{
                    try{
                        Bitmap b=getContentResolver().loadThumbnail(Uri.parse(p.previewUri()),new Size(dp(160),dp(180)),null);
                        cache.put(key,b);
                        runOnUiThread(()->{if(key.equals(target.getTag()))target.setImageBitmap(b);});
                    }catch(Exception ignored){}
                });
            }
            return tile;
        }
    }
}

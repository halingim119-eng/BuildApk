package com.workspacefinder.app;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.os.Build;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.view.Gravity;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int PICK_FOLDER = 1;
    private Uri root;
    private EditText query;
    private CheckBox exact;
    private TextView status, folder;
    private LinearLayout results;
    private Button search, save;
    private final ArrayList<Item> found = new ArrayList<>();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private static class Item {
        Uri uri; String name, path;
        Item(Uri u, String n, String p) { uri=u; name=n; path=p; }
    }
    private int dp(int n) { return (int)(getResources().getDisplayMetrics().density*n+0.5f); }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page = new LinearLayout(this); page.setOrientation(1); page.setPadding(dp(18),dp(18),dp(18),dp(18));
        TextView title = new TextView(this); title.setText("Workspace 파일 찾기"); title.setTextSize(23); title.setGravity(Gravity.CENTER); page.addView(title);
        folder = new TextView(this); folder.setText("먼저 Delta workspace 폴더를 선택하세요."); page.addView(folder);
        Button choose = new Button(this); choose.setText("검색할 폴더 선택"); page.addView(choose);
        choose.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try { startActivityForResult(intent, PICK_FOLDER); } catch (Exception e) { toast("폴더 선택 화면을 열 수 없어요."); }
        });
        query = new EditText(this); query.setSingleLine(true); query.setHint("찾을 파일 이름"); page.addView(query);
        exact = new CheckBox(this); exact.setText("이름이 정확히 일치하는 파일만"); page.addView(exact);
        search = new Button(this); search.setText("검색"); page.addView(search);
        status = new TextView(this); status.setText("대소문자를 구분하지 않고 하위 폴더까지 검색해요."); page.addView(status);
        save = new Button(this); save.setText("찾은 파일 모두 다운로드"); save.setEnabled(false); page.addView(save);
        ScrollView scroll = new ScrollView(this); results = new LinearLayout(this); results.setOrientation(1); scroll.addView(results);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("downloads", "다운로드", NotificationManager.IMPORTANCE_DEFAULT));
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 12);
        String saved = getPreferences(0).getString("folder",null);
        if(saved != null) { root=Uri.parse(saved); folder.setText("선택한 폴더: "+DocumentsContract.getTreeDocumentId(root)); }
        search.setOnClickListener(v -> startSearch());
        save.setOnClickListener(v -> saveAll());
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==PICK_FOLDER && result==RESULT_OK && data!=null && data.getData()!=null) {
            root=data.getData();
            try { getContentResolver().takePersistableUriPermission(root,Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException e) { root=null; toast("폴더 읽기 권한을 얻지 못했어요."); return; }
            getPreferences(0).edit().putString("folder",root.toString()).apply();
            folder.setText("선택한 폴더: "+DocumentsContract.getTreeDocumentId(root));
            found.clear(); results.removeAllViews(); save.setEnabled(false);
        }
    }
    private void startSearch() {
        final Uri selected=root; final String term=query.getText().toString().trim().toLowerCase(Locale.ROOT); final boolean matchExact=exact.isChecked();
        if(selected==null) { toast("먼저 폴더를 선택하세요."); return; }
        if(term.isEmpty()) { toast("검색어를 입력하세요."); return; }
        search.setEnabled(false); save.setEnabled(false); results.removeAllViews(); status.setText("검색 중...");
        worker.execute(() -> {
            ArrayList<Item> list=new ArrayList<>(); int[] errors={0};
            try { walk(selected,DocumentsContract.getTreeDocumentId(selected),"",term,matchExact,list,errors); }
            catch(Exception e) { errors[0]++; }
            runOnUiThread(() -> {
                found.clear(); found.addAll(list);
                status.setText("검색 완료: "+list.size()+"개"+(errors[0]>0?" / 읽지 못한 폴더 "+errors[0]+"개":""));
                for(Item item:list) {
                    TextView row=new TextView(this); row.setPadding(0,dp(10),0,dp(10));
                    row.setText(item.name+"\n"+item.path); results.addView(row);
                    Button download=new Button(this); download.setText("다운로드");
                    download.setOnClickListener(v -> downloadFiles(new ArrayList<>(Collections.singletonList(item))));
                    results.addView(download);
                }
                search.setEnabled(true); save.setEnabled(!list.isEmpty());
            });
        });
    }
    private void walk(Uri tree,String id,String path,String term,boolean exactMatch,ArrayList<Item> list,int[] errors) {
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE};
        try(Cursor c=getContentResolver().query(children,columns,null,null,null)) {
            if(c==null) { errors[0]++; return; }
            while(c.moveToNext()) {
                String childId=c.getString(0), name=c.getString(1), mime=c.getString(2);
                if(childId==null || name==null) continue;
                String relative=path.isEmpty()?name:path+"/"+name;
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) walk(tree,childId,relative,term,exactMatch,list,errors);
                else {
                    String lower=name.toLowerCase(Locale.ROOT);
                    if(exactMatch?lower.equals(term):lower.contains(term))
                        list.add(new Item(DocumentsContract.buildDocumentUriUsingTree(tree,childId),name,relative));
                }
            }
        } catch(Exception e) { errors[0]++; }
    }
    private void saveAll() {
        downloadFiles(new ArrayList<>(found));
    }
    private void downloadFiles(ArrayList<Item> snapshot) {
        save.setEnabled(false); search.setEnabled(false); status.setText("다운로드 중...");
        notifyDownload("파일 " + snapshot.size() + "개 다운로드 중...", "다운로드를 진행하고 있어요.", true);
        worker.execute(() -> {
            int success=0; ArrayList<String> failures=new ArrayList<>(); ContentResolver resolver=getContentResolver();
            for(Item item:snapshot) {
                Uri dest=null;
                try {
                    ContentValues values=new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME,item.name);
                    values.put(MediaStore.Downloads.MIME_TYPE,"application/octet-stream");
                    values.put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);
                    values.put(MediaStore.Downloads.IS_PENDING,1);
                    dest=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
                    if(dest==null) throw new IOException("저장할 파일을 만들 수 없음");
                    try(InputStream in=resolver.openInputStream(item.uri); OutputStream out=resolver.openOutputStream(dest)) {
                        if(in==null || out==null) throw new IOException("파일을 열 수 없음");
                        byte[] buf=new byte[32768]; int n; while((n=in.read(buf))!=-1) out.write(buf,0,n);
                    }
                    ContentValues done=new ContentValues(); done.put(MediaStore.Downloads.IS_PENDING,0); resolver.update(dest,done,null,null); success++;
                } catch(Exception e) { if(dest!=null) resolver.delete(dest,null,null); failures.add(item.path+": "+e.getClass().getSimpleName()); }
            }
            final int count=success;
            notifyDownload("다운로드 완료", count + " / " + snapshot.size() + "개 저장됨", false);
            runOnUiThread(() -> {
                status.setText("저장 완료: "+count+" / "+snapshot.size()+"개\n경로: 다운로드"+(failures.isEmpty()?"":"\n실패: "+String.join(", ",failures)));
                search.setEnabled(true); save.setEnabled(!found.isEmpty());
            });
        });
    }
    private void notifyDownload(String title, String text, boolean progress) {
        try {
            Notification.Builder b=new Notification.Builder(this, "downloads")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title).setContentText(text).setOnlyAlertOnce(true)
                .setOngoing(progress).setAutoCancel(!progress);
            if(progress) b.setProgress(0,0,true);
            getSystemService(NotificationManager.class).notify(1001,b.build());
        } catch(SecurityException ignored) {}
    }
    private void toast(String text) { Toast.makeText(this,text,Toast.LENGTH_LONG).show(); }
    @Override protected void onDestroy() { super.onDestroy(); worker.shutdown(); }
}

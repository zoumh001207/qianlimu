package cn.crossdesk.mobile;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 会话缓存和系统文档的读写都由独立线程处理，不占用界面或 RTC 线程。 */
final class SessionDocuments {
    interface Prepared { void ready(File file,String name); void failed(); }
    private final Context context;
    private final ExecutorService io=Executors.newSingleThreadExecutor(r->new Thread(r,"QianLiMu documents"));
    final File directory;
    private volatile boolean closed;
    SessionDocuments(Context context){
        this.context=context.getApplicationContext();
        directory=new File(context.getCacheDir(),"transfers/"+UUID.randomUUID());
    }
    void prepare(Uri uri,Prepared callback){
        io.execute(()->{
            File staged=null;
            try{
                if(closed)return;
                String name = displayName(uri);
                Files.createDirectories(directory.toPath());
                staged=File.createTempFile("sending-",".part",directory);
                try(InputStream input=context.getContentResolver().openInputStream(uri);OutputStream output=new FileOutputStream(staged)){
                    if(input==null)throw new IOException("No input");
                    copy(input,output);
                }
                if(closed){Files.deleteIfExists(staged.toPath());return;}
                callback.ready(staged,name);
            }catch(Exception error){
                if(staged!=null)staged.delete();
                if(!closed)callback.failed();
            }
        });
    }
    private String displayName(Uri uri) {
        try (Cursor result = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (result != null && result.moveToFirst()) {
                int index = result.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return safeName(result.getString(index));
            }
        } catch (RuntimeException ignored) {
            // 有些云盘只支持打开文件流，读不到显示名时仍要尝试读取用户选择的内容。
        }
        return "file";
    }

    static String documentType(String name) {
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
            if (mime != null && !mime.isEmpty()) return mime;
        }
        return "application/octet-stream";
    }

    // 仅在出现多份待另存文件时批量读取大小。缓存失效与空文件要分开表示。
    void sizes(List<File> files, Consumer<Map<File, Long>> completion) {
        if (closed) return;
        io.execute(() -> {
            var result = new HashMap<File, Long>();
            for (File file : files) {
                if (closed) return;
                try {
                    result.put(file, Files.size(file.toPath()));
                } catch (IOException | SecurityException ignored) {
                    // 未知大小不阻塞其他文件，另存时仍以实际打开结果为准。
                }
            }
            if (!closed) completion.accept(result);
        });
    }

    void save(File file,Uri uri,Consumer<Boolean> completion){
        io.execute(()->{
            boolean success=false;
            try{
                if(closed)return;
                try(InputStream input=new FileInputStream(file);OutputStream output=context.getContentResolver().openOutputStream(uri,"wt")){
                    if(output==null)throw new IOException("No output");
                    copy(input,output);
                }
                success=true;
                releaseSavedCopy(file);
            }catch(Exception ignored){ }
            if(!closed)completion.accept(success);
        });
    }
    // 只回收当前会话的独立收件目录，输出流成功关闭后才释放。失败时继续保留重试。
    private void releaseSavedCopy(File file) {
        try {
            var inbox = directory.toPath().toRealPath().resolve("received");
            var source = file.toPath().toRealPath();
            var folder = source.getParent();
            if (folder == null || !inbox.equals(folder.getParent())
                    || Files.isSymbolicLink(file.toPath()) || Files.isSymbolicLink(file.getParentFile().toPath())) return;
            Files.deleteIfExists(source);
            Files.deleteIfExists(folder);
        } catch (IOException | SecurityException ignored) {
            // 若仍有其他项目或系统正在占用，交给会话清理，不能把成功的另存误报为失败。
        }
    }

    private void copy(InputStream input,OutputStream output)throws IOException{
        byte[] bytes=new byte[64*1024];int count;
        while((count=input.read(bytes))!=-1){if(closed)throw new IOException("Session closed");output.write(bytes,0,count);}
    }
    static String safeName(String value){
        if(value==null)return "file";
        value=value.replace('\\','/');value=value.substring(value.lastIndexOf('/')+1).replaceAll("[\\p{Cntrl}:]","_");
        return value.isEmpty()||value.equals(".")||value.equals("..")||value.getBytes(StandardCharsets.UTF_8).length>240?"file":value;
    }
    // 原生文件句柄已关闭，等队列中的文档操作退出后统一清理。
    void close(){closed=true;io.execute(()->remove(directory));io.shutdown();}
    private static void remove(File file){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child);file.delete();}
}

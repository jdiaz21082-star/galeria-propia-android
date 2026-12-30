package com.galeria.propia;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Servicio Shizuku. Enumera unidades y audita únicamente una carpeta DCIM validada. */
public class NomediaUserService extends INomediaService.Stub {
    private static final String[] ROOTS={"/storage","/mnt/media_rw"};
    private static final Set<String> IMAGE=extensions(".jpg .jpeg .png .webp .heic .heif .gif .bmp .tif .tiff .dng .cr2 .cr3 .nef .nrw .arw .srf .sr2 .orf .rw2 .pef .raf .3fr .fff .iiq .jxl .avif .jp2 .j2k .apng .svg");
    private static final Set<String> VIDEO=extensions(".mp4 .m4v .mov .3gp .3g2 .mkv .webm .avi .wmv .flv .mpeg .mpg .mts .m2ts .ts .vob .ogv .hevc .m2v .asf .divx");
    private final List<String> mediaCache=new ArrayList<>();
    private static Set<String> extensions(String text){Set<String>s=new LinkedHashSet<>();for(String x:text.split(" "))s.add(x);return s;}

    @Override public synchronized String[] getStorageRoots(){
        LinkedHashSet<String> result=new LinkedHashSet<>();
        addRoot(result,new File("/storage/emulated/0"));
        File storage=new File("/storage");File[] entries=storage.listFiles();
        if(entries!=null)for(File entry:entries){String n=entry.getName();if("emulated".equals(n)||"self".equals(n)||"obb".equals(n))continue;if(entry.isDirectory()&&entry.canRead())addRoot(result,entry);}
        return result.toArray(new String[0]);
    }
    private void addRoot(Set<String> result,File candidate){try{File f=candidate.getCanonicalFile();if(f.isDirectory()&&f.canRead()&&isSharedStoragePath(f.getPath()))result.add(f.getPath());}catch(Exception ignored){}}
    @Override public synchronized String[] listDirectories(String requested){
        if(requested==null)return new String[0];
        try{File dir=new File(requested).getCanonicalFile();if(!isSharedStoragePath(dir.getPath())||!dir.isDirectory()||!dir.canRead())return new String[0];
            File[] files=dir.listFiles();if(files==null)return new String[0];ArrayList<String> out=new ArrayList<>();
            for(File f:files)try{if(Files.isSymbolicLink(f.toPath())||!f.isDirectory())continue;String p=f.getCanonicalPath();if(isSharedStoragePath(p)&&p.startsWith(dir.getPath()+File.separator))out.add(p);}catch(Exception ignored){}
            out.sort(String.CASE_INSENSITIVE_ORDER);return out.toArray(new String[0]);
        }catch(Exception e){return new String[0];}
    }
    @Override public synchronized String[] scanDcim(String requested) {
        ArrayList<String> report=new ArrayList<>();
        try{
            if(requested==null)throw new IllegalArgumentException("No se recibió una carpeta.");
            File root=new File(requested).getCanonicalFile();String path=root.getPath();
            if(!"DCIM".equalsIgnoreCase(root.getName())||!root.isDirectory()||!isSharedStoragePath(path))throw new IllegalArgumentException("La ruta no es una carpeta DCIM válida del almacenamiento compartido.");
            long total=0,images=0,videos=0,unknown=0,hidden=0,longNames=0;int unreadable=0,dirs=0;
            LinkedHashMap<String,Long> extCounts=new LinkedHashMap<>();ArrayList<String> markerPaths=new ArrayList<>(),errorPaths=new ArrayList<>();
            File ancestor=root;
            while(ancestor!=null&&isSharedStoragePath(ancestor.getPath())){File marker=new File(ancestor,".nomedia");if(marker.isFile()&&markerPaths.size()<60)markerPaths.add(".nomedia: "+marker.getPath()+(ancestor.equals(root)?" (DCIM)":" (carpeta superior)"));ancestor=ancestor.getParentFile();}
            ArrayDeque<File> stack=new ArrayDeque<>();stack.push(root);Set<String> visited=new LinkedHashSet<>();
            while(!stack.isEmpty()){
                File dir=stack.pop();
                try{
                    if(Files.isSymbolicLink(dir.toPath()))continue;String canonical=dir.getCanonicalPath();
                    if(!canonical.equals(path)&&!canonical.startsWith(path+File.separator))continue;if(!visited.add(canonical))continue;dirs++;
                    File[] children=dir.listFiles();if(children==null){unreadable++;if(errorPaths.size()<30)errorPaths.add("No se pudo leer: "+canonical);continue;}
                    for(File child:children)try{
                        if(Files.isSymbolicLink(child.toPath()))continue;if(child.isDirectory()){stack.push(child);continue;}if(!child.isFile())continue;
                        String name=child.getName(),lower=name.toLowerCase(Locale.ROOT);if(".nomedia".equals(lower)){if(markerPaths.size()<60)markerPaths.add(".nomedia: "+child.getPath());continue;}
                        total++;if(name.startsWith("."))hidden++;if(name.length()>180)longNames++;
                        int dot=lower.lastIndexOf('.');String ext=dot>=0?lower.substring(dot):"(sin extensión)";
                        extCounts.put(ext,extCounts.containsKey(ext)?extCounts.get(ext)+1L:1L);
                        if(IMAGE.contains(ext))images++;else if(VIDEO.contains(ext))videos++;else unknown++;
                    }catch(Exception e){unreadable++;if(errorPaths.size()<30)errorPaths.add("Error al revisar: "+child.getPath()+" · "+e.getClass().getSimpleName());}
                }catch(Exception e){unreadable++;if(errorPaths.size()<30)errorPaths.add("Error de carpeta: "+dir.getPath()+" · "+e.getClass().getSimpleName());}
            }
            report.add("Carpetas recorridas: "+dirs);report.add("Archivos físicos encontrados: "+total);report.add("Imágenes por extensión reconocida: "+images);report.add("Videos por extensión reconocida: "+videos);report.add("Otros archivos / formatos por identificar: "+unknown);
            report.add("Archivos ocultos (nombre comienza con punto): "+hidden);report.add("Nombres largos (>180 caracteres): "+longNames);report.add("Carpetas o archivos con errores de lectura: "+unreadable);report.add("Marcadores .nomedia detectados: "+markerPaths.size());report.addAll(markerPaths);
            if(!errorPaths.isEmpty()){report.add("DETALLES DE ERRORES (máximo 30):");report.addAll(errorPaths);}
            report.add("EXTENSIONES ENCONTRADAS:");extCounts.entrySet().stream().sorted((a,b)->Long.compare(b.getValue(),a.getValue())).limit(35).forEach(e->report.add(e.getKey()+" : "+e.getValue()));
            report.add("Alcance: únicamente "+path+" y sus subcarpetas. No se recorrieron otras carpetas.");
        }catch(Exception e){report.clear();report.add("ERROR: "+e.getClass().getSimpleName()+" · "+e.getMessage());}
        return report.toArray(new String[0]);
    }
    @Override public synchronized String[] findNomedia(){LinkedHashSet<String> found=new LinkedHashSet<>();for(String root:ROOTS)walk(new File(root),false,found);return found.toArray(new String[0]);}
    @Override public synchronized String[] deleteNomedia(String[] paths){
        ArrayList<String> removed=new ArrayList<>();if(paths==null)return new String[0];
        for(String path:paths){if(path==null||!path.endsWith("/.nomedia"))continue;try{File f=new File(path).getCanonicalFile();if(isSharedStoragePath(f.getPath())&&".nomedia".equals(f.getName())&&f.isFile()&&f.delete())removed.add(f.getPath());}catch(Exception ignored){}}
        mediaCache.clear();return removed.toArray(new String[0]);
    }
    @Override public synchronized String[] findMediaFiles(String[] folders,int offset,int limit){
        if(offset<0||limit<1||limit>500)return new String[0];
        if(offset==0){LinkedHashSet<String> found=new LinkedHashSet<>();if(folders!=null)for(String folder:folders){if(folder==null)continue;try{File d=new File(folder).getCanonicalFile();if(isSharedStoragePath(d.getPath())&&d.isDirectory())walk(d,true,found);}catch(Exception ignored){}}mediaCache.clear();mediaCache.addAll(found);}
        if(offset>=mediaCache.size())return new String[0];return mediaCache.subList(offset,Math.min(mediaCache.size(),offset+limit)).toArray(new String[0]);
    }
    private void walk(File root,boolean mediaOnly,Set<String> result){
        ArrayDeque<File> pending=new ArrayDeque<>();pending.push(root);Set<String> visited=new LinkedHashSet<>();
        while(!pending.isEmpty()){File current=pending.pop();try{if(Files.isSymbolicLink(current.toPath()))continue;String canonical=current.getCanonicalPath();if(!isSharedStoragePath(canonical)||!visited.add(canonical))continue;
            if(current.isDirectory()){File[] children=current.listFiles();if(children==null)continue;for(File child:children){if(child.isDirectory())pending.push(child);else if(mediaOnly?isMediaFile(child.getName()):".nomedia".equals(child.getName()))result.add(child.getCanonicalPath());}}
            else if(mediaOnly&&isMediaFile(current.getName()))result.add(canonical);else if(!mediaOnly&&".nomedia".equals(current.getName()))result.add(canonical);
        }catch(Exception ignored){}}
    }
    private boolean isSharedStoragePath(String path){if(path==null)return false;for(String root:ROOTS)if(path.equals(root)||path.startsWith(root+File.separator))return true;return false;}
    private boolean isMediaFile(String name){String lower=name.toLowerCase(Locale.ROOT);return IMAGE.stream().anyMatch(lower::endsWith)||VIDEO.stream().anyMatch(lower::endsWith);}
}

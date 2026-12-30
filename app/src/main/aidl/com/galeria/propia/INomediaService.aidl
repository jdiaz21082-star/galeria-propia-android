package com.galeria.propia;
interface INomediaService {
    String[] findNomedia();
    String[] deleteNomedia(in String[] paths);
    String[] findMediaFiles(in String[] folders, int offset, int limit);
    String[] scanDcim(String requestedPath);
    String[] getStorageRoots();
    String[] listDirectories(String path);
}

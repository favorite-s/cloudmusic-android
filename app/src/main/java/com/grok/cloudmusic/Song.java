package com.grok.cloudmusic;

public class Song {
    public String id;
    public String name;
    public long size;
    /** 联网校正后的歌手/歌名（文件名顺序放反时用），为空则按文件名拆。 */
    public String artist;
    public String title;

    public Song(String id, String name, long size) {
        this.id = id;
        this.name = name;
        this.size = size;
    }
}

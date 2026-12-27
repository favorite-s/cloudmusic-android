package com.grok.cloudmusic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;

public class LxSourceCatalogTest {
    @Test
    public void parsesNameUrlDirectoryAndSkipsMirrorLinks() {
        String text = "每种音源包含两个链接，第一个是原始链接，第二个是加速链接\n\n"
                + "长青\nhttps://example.test/changqing/latest.js\nhttps://mirror.test/changqing/latest.js\n\n"
                + "飞长道\nhttps://example.test/feichangdao/latest.js\nhttps://mirror.test/feichangdao/latest.js\n\n"
                + "素音\nhttps://example.test/suyin/latest.js\nhttps://mirror.test/suyin/latest.js\n";
        ArrayList<OnlineSearch.Source> list = LxSourceCatalog.parse(text);
        assertEquals(3, list.size());
        assertEquals("长青", list.get(0).name);
        assertEquals("https://example.test/changqing/latest.js", list.get(0).baseUrl);
        assertEquals("飞长道", list.get(1).name);
        assertEquals("素音", list.get(2).name);
        assertTrue(list.get(1).isLx());
    }

    @Test
    public void executableScriptIsNotMistakenForCatalog() {
        String js = "globalThis.lx.on('request', ({source, action}) => { return {promise: Promise.resolve({})} })\n"
                + "// https://example.test/a.js\n// https://example.test/b.js";
        assertTrue(LxSourceCatalog.parse(js).isEmpty());
        assertFalse(LxSourceCatalog.isPreferredSearchName("音源1"));
        assertTrue(LxSourceCatalog.isPreferredSearchName("飞长道"));
    }

    @Test
    public void mergeDeduplicatesAndOnlyEnablesPreferredSearchSources() {
        ArrayList<OnlineSearch.Source> found = LxSourceCatalog.parse(
                "长青\nhttps://example.test/a.js\n飞长道\nhttps://example.test/b.js\n素音\nhttps://example.test/c.js");
        ArrayList<OnlineSearch.Source> all = new ArrayList<>();
        assertEquals(3, LxSourceCatalog.mergeInto(all, found));
        assertFalse(all.get(0).enabled);
        assertTrue(all.get(1).enabled);
        assertTrue(all.get(2).enabled);
        assertEquals(0, LxSourceCatalog.mergeInto(all, found));
    }

    @Test
    public void handlesMarkdownBackticksAndQueryParameters() {
        ArrayList<OnlineSearch.Source> list = LxSourceCatalog.parse(
                "# 音源目录\n"
                + "[飞长道](https://example.test/a.js?next=http://b.test/x)\n"
                + "`素音`: `https://example.test/s.js`。\n");
        // 两条无“每种音源”表头也应按目录识别（>=2项）
        assertEquals(2, list.size());
        assertEquals("飞长道", list.get(0).name);
        assertEquals("https://example.test/a.js?next=http://b.test/x", list.get(0).baseUrl);
        assertEquals("素音", list.get(1).name);
        assertEquals("https://example.test/s.js", list.get(1).baseUrl);
    }
}

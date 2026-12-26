// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.util.Xml;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.*;
import org.xmlpull.v1.XmlPullParser;

/** Font families that Android names, which is also the list the subtitle renderer searches. */
final class Fonts {
    private static List<String> names;

    static synchronized List<String> families() {
        if (names != null) return names;
        Set<String> found = new TreeSet<>();
        try (InputStream in = new FileInputStream("/system/etc/fonts.xml")) {
            XmlPullParser xml = Xml.newPullParser();
            xml.setInput(in, null);
            for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next())
                if (event == XmlPullParser.START_TAG && ("family".equals(xml.getName()) || "alias".equals(xml.getName()))) {
                    String name = xml.getAttributeValue(null, "name");
                    if (name != null) found.add(name);
                }
        } catch (Exception unreadable) { found.clear(); }
        return names = new ArrayList<>(found);
    }
}

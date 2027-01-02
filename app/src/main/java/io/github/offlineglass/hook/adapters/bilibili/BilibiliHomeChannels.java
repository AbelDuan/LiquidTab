package io.github.offlineglass.hook.adapters.bilibili;

import java.util.*;

/** Labels are semantic identities; positions always come from the current native row. */
public final class BilibiliHomeChannels {
    /** The native channel strip can switch contrast for a banner even while hidden. */
    static boolean dark(Boolean navigation, Boolean forced, Boolean previous, boolean night) {
        if (navigation != null) return navigation;
        if (forced != null) return forced;
        return previous != null ? previous : night;
    }
    static int labelColor(boolean dark) { return dark ? 0xffcdcbd2 : 0xff2c2c2c; }
    static int actionColor(boolean dark) { return dark ? 0xffffffff : 0xff2c2c2c; }
    static int sceneColor(boolean dark) { return dark ? 0xff17181a : 0xffffffff; }
    private static final Set<String> PINNED=Set.of("直播","推荐","影视");
    public static List<String> visible(List<String> nativeOrder,String selected) {
        List<String> result=new ArrayList<>();
        for(String label:nativeOrder) if((PINNED.contains(label) || label.equals(selected)) && !result.contains(label)) result.add(label);
        return result;
    }
    public static Map<String,Float> positions(List<String> labels) {
        Map<String,Float> result=new LinkedHashMap<>();
        int count=labels.size()+1;
        result.put("",0.5f/count); // Existing 'more' action remains the first slot.
        for(int i=0;i<labels.size();i++)result.put(labels.get(i),(i+1.5f)/count);
        return result;
    }
}

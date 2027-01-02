package io.github.offlineglass.hook.adapters.reddit;

import java.util.Arrays;
import java.util.List;

/** These are settings IDs, never assumed native child positions. */
public final class RedditPages {
    public static final int CREATE = 2;
    public static final int COUNT = 5;
    public static int[] resolve(List<String> roles) {
        if (roles.size() < 3 || roles.size() > COUNT) return null;
        int[] positions = new int[COUNT];
        Arrays.fill(positions, -1);
        for (int i = 0; i < roles.size(); i++) {
            int slot = switch (roles.get(i)) {
                case "Home" -> 0;
                case "Post" -> CREATE;
                case "Inbox", "UnifiedInbox" -> 3;
                case "Profile" -> 4;
                default -> 1; // The optional discovery destination varies by account.
            };
            if (positions[slot] >= 0) return null;
            positions[slot] = i;
        }
        return positions[0] >= 0 && positions[3] >= 0 && positions[4] >= 0 ? positions : null;
    }

    public static int uniqueIndex(List<String> labels, List<String> fromModel) {
        int match = -1;
        for (int i = 0; i < labels.size(); i++) {
            if (!fromModel.contains(labels.get(i))) continue;
            if (match >= 0) return -1;
            match = i;
        }
        return match;
    }
}

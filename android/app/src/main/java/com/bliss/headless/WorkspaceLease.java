package com.bliss.headless;

/** Generation ownership for a user-selected local virtual workspace. */
final class WorkspaceLease {
    private String owner = "";
    private int origin = -1;
    enum Decision { CREATE, REUSE, REPLACE_EMPTY, BUSY, WAIT, INVALID }

    static boolean valid(String token, int origin) {
        return origin >= 0 && token != null && token.matches("[a-f0-9]{32}");
    }
    private static boolean physical(int id) { return id >= 0 && id <= 1; }
    private boolean sameOrigin(int other) { return origin==other || (physical(origin)&&physical(other)); }

    Decision decide(String token, int other, boolean hasLocal, boolean ready, boolean ownedEmpty) {
        if (!valid(token,other)) return Decision.INVALID;
        if (!hasLocal) return Decision.CREATE;
        if (sameOrigin(other)) {
            if (ready) return Decision.REUSE;
            return ownedEmpty ? Decision.REPLACE_EMPTY : Decision.WAIT;
        }
        // A physical user can clear a proven empty test workspace; a different
        // virtual display must not supersede an active user workspace.
        if (physical(other) && origin>1 && ownedEmpty) return Decision.REPLACE_EMPTY;
        return Decision.BUSY;
    }
    void assign(String token,int origin) {
        if(!valid(token,origin)) throw new IllegalArgumentException("invalid workspace owner");
        this.owner=token; this.origin=origin;
    }
    boolean owns(String token) { return !owner.isEmpty() && owner.equals(token); }
    void clear() { owner=""; origin=-1; }
}

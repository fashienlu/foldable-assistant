// Linux evdev protocol B. No heap, timestamps, history or device access here.
enum { SLOTS=10, TOTAL=20, LIMIT=16, SYN=0, KEY=1, ABS=3, REPORT=0, DROPPED=3,
       TOUCH=330, SLOT=47, X=53, Y=54, TRACK=57 };
typedef struct { int type, code, value; } Event;
typedef struct { int raw, x, y, active, replaced; } Contact;
typedef struct { int id, x, y; } Sent;
typedef struct {
    Contact input[TOTAL];
    Sent output[TOTAL]; // zero id = vacant
    int slot[2], count, sequence;
} Merge;
typedef int (*Writer)(const Event *, int);

static int fresh(Merge *m) {
    for (;;) {
        m->sequence = m->sequence % 65535 + 1;
        int i=0;
        while (i<TOTAL && m->output[i].id!=m->sequence) ++i;
        if (i==TOTAL) return m->sequence;
    }
}

static int flushPanel(Merge *m,int panel,Writer writeFrame) {
    int start=panel*SLOTS, end=start+SLOTS, maxX=panel?1207:1223, maxY=panel?1391:2911;
    int total=0;
    for (int i=0;i<TOTAL;i++) {
        if (i<start || i>=end) { total+=!!m->output[i].id; continue; }
        Contact *c=&m->input[i];
        if (!c->active) continue;
        if (c->x<0 || c->x>maxX || c->y<0 || c->y>maxY) return -1;
        for (int j=start;j<i;j++)
            if (m->input[j].active && m->input[j].raw==c->raw) return -1;
        ++total;
    }
    if (total>LIMIT) return -1;
    // Separate reports for replacements so InputReader sees the old contact lift.
    for (int phase=0;phase<2;phase++) {
        Event out[2+4*SLOTS];
        int n=1;
        for (int i=start;i<end;i++) {
            Contact *c=&m->input[i];
            Sent *s=&m->output[i];
            if (!phase) {
                if (s->id && (!c->active || c->replaced)) {
                    out[n++]=(Event){ABS,SLOT,i};
                    out[n++]=(Event){ABS,TRACK,-1};
                    s->id=0;
                    --m->count;
                }
                continue;
            }
            c->replaced=0;
            if (!c->active) continue;
            int x=panel?((maxX-c->x)*1223+maxX/2)/maxX:c->x;
            int y=panel?((maxY-c->y)*2911+maxY/2)/maxY:c->y;
            if (s->id && s->x==x && s->y==y) continue;
            out[n++]=(Event){ABS,SLOT,i};
            if (!s->id) {
                ++m->count;
                s->id=fresh(m);
                out[n++]=(Event){ABS,TRACK,s->id};
            }
            out[n++]=(Event){ABS,X,s->x=x};
            out[n++]=(Event){ABS,Y,s->y=y};
        }
        if (n>1) {
            out[0]=(Event){KEY,TOUCH,m->count!=0};
            out[n++]=(Event){SYN,REPORT,0};
            if (writeFrame(out,n)) return -1;
        }
    }
    return 0;
}

// Any error is terminal: remove the virtual device, never fabricate a tap on abort.
static int feed(Merge *m,int p,Event e,Writer writer) {
    if ((unsigned)p>1) return -1;
    if (e.type==SYN) {
        if (e.code==DROPPED) return -1;
        return e.code==REPORT ? flushPanel(m,p,writer) : 0;
    }
    if (e.type!=ABS) return 0;
    if (e.code==SLOT) {
        if ((unsigned)e.value>=SLOTS) return -1;
        m->slot[p]=e.value;
        return 0;
    }
    Contact *c=&m->input[p*SLOTS+m->slot[p]];
    if (e.code==TRACK) {
        if (e.value < -1) return -1;
        if (!c->active || e.value!=c->raw) c->replaced=1;
        c->active=e.value>=0;
        c->raw=e.value;
    }
    // Type B suppresses unchanged axes even after a lift.
    if (e.code==X) c->x=e.value;
    if (e.code==Y) c->y=e.value;
    return 0;
}

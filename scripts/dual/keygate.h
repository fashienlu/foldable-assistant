// Physical volume-down tap proves the emergency path, then volume-up confirms.
// A second key edge after confirmation always aborts.
typedef struct { int index; long started; } KeyGate;
static int keyEdge(KeyGate *g,int up,int value,long now) {
    if (g->index>=4 || up!=(g->index>=2) || value!=1-(g->index%2)) return -1;
    if (value) g->started=now;
    else if (now-g->started<40 || now-g->started>1200) return -1;
    return ++g->index==4;
}

#include "merge.h"
#include "lease.h"
#include "keygate.h"
static Merge m;
static int frames, bad, reject;
static Sent decoded[TOTAL];
static int receive(const Event *e,int n) {
    if (reject) return -1;
    ++frames;
    int slot=-1, live=0;
    if (e[0].type!=KEY || e[0].code!=TOUCH || e[n-1].type!=SYN || e[n-1].code!=REPORT) bad=1;
    for (int i=1;i<n-1;i++) {
        int v=e[i].value;
        if (e[i].type!=ABS) return -1;
        if (e[i].code==SLOT) { slot=v; continue; }
        if ((unsigned)slot>=TOTAL) return -1;
        Sent *s=decoded+slot;
        if (e[i].code==TRACK) {
            if (!!s->id==(v>=0)) bad=1;
            s->id=v<0?0:v;
        } else if (e[i].code==X) s->x=v;
        else if (e[i].code==Y) s->y=v;
        else bad=1;
    }
    for (int i=0;i<TOTAL;i++) if (decoded[i].id) {
        live++;
        for (int j=0;j<i;j++) if (decoded[j].id==decoded[i].id) bad=1;
    }
    if (!!live!=e[0].value || live!=m.count) bad=1;
    return 0;
}
#define CHECK(expr) do { if (!(expr) || bad) return __LINE__; } while (0)
static int axis(int p,int code,int value) { return feed(&m,p,(Event){ABS,code,value},receive); }
static int syncPanel(int p) { return feed(&m,p,(Event){SYN,REPORT,0},receive); }
static int down(int p,int slot,int id) {
    return axis(p,SLOT,slot)||axis(p,TRACK,id)||axis(p,X,0)||axis(p,Y,0)||syncPanel(p);
}
int main(void) {
    KeyGate g={0};
    CHECK(keyEdge(&g,1,1,0)<0);
    CHECK(!keyEdge(&g,0,1,0) && keyEdge(&g,0,0,5)<0);
    g.index=0;
    CHECK(!keyEdge(&g,0,1,100) && !keyEdge(&g,0,0,200));
    CHECK(!keyEdge(&g,1,1,300) && keyEdge(&g,1,0,400)==1);
    CHECK(keyEdge(&g,0,1,410)<0 && keyEdge(&g,1,1,410)<0);
    Lease lease=waiting(0);
    CHECK(renew(&lease,0,'H') && renew(&lease,3000,'A'));
    CHECK(!renew(&lease,100,'A') && renew(&lease,101,'A'));
    CHECK(!expired(&lease,399) && expired(&lease,400) && renew(&lease,400,'H'));
    lease=waiting(0);
    CHECK(!renew(&lease,0,'A'));
    for (int t=50;t<8000;t+=50) CHECK(!renew(&lease,t,'H'));
    CHECK(expired(&lease,8000) && renew(&lease,8000,'H'));
    for (int first=0;first<2;first++) {
        CHECK(!down(first,0,42));
        int id=decoded[first*10].id;
        CHECK(id && !down(1-first,0,42) && decoded[first*10].id==id);
        CHECK(decoded[10].x==1223 && decoded[10].y==2911 && decoded[0].x==0 && decoded[0].y==0);
        CHECK(!axis(1,X,1207) && !axis(1,Y,1391));
        CHECK(!axis(0,X,510) && !syncPanel(0) && decoded[10].x==1223);
        CHECK(!syncPanel(1) && decoded[10].x==0 && decoded[10].y==0 && decoded[0].x==510);
        CHECK(!axis(1,Y,691) && !syncPanel(1) && decoded[10].y==1465);
        CHECK(!axis(0,Y,691) && !syncPanel(0) && decoded[0].y==691);
        int before=frames;
        CHECK(!syncPanel(1) && frames==before);
        CHECK(!axis(1-first,TRACK,-1) && !syncPanel(1-first) && m.count==1 && decoded[first*10].id==id);
        CHECK(!axis(first,TRACK,-1) && !axis(first,TRACK,42) && !syncPanel(first));
        CHECK(frames==before+3 && decoded[first*10].id!=id);
        CHECK(!axis(first,TRACK,-1) && !syncPanel(first) && !m.count);
    }
    // Keep A down across delayed, repeated B taps. Opposite movement in
    // front coordinates corresponds to increasing raw X on both panels.
    for (int a=0;a<2;a++) {
        int b=1-a;
        CHECK(!down(a,0,7));
        int aid=decoded[a*10].id;
        for (int t=1;t<=300;t++) {
            int old=decoded[a*10].x;
            CHECK(!axis(a,X,t) && !syncPanel(a));
            int pos=decoded[a*10].x;
            CHECK(a?pos<old:pos>old);
            if (t<50) continue;
            if (!(t%5)) CHECK(!down(b,0,7));
            int bid=decoded[b*10].id;
            int last=decoded[b*10].x;
            CHECK(bid && !axis(b,X,t) && !syncPanel(b));
            CHECK(b?decoded[b*10].x<last:decoded[b*10].x>last);
            CHECK(decoded[b*10].id==bid && decoded[a*10].id==aid && decoded[a*10].x==pos);
            if (t%5==4) CHECK(!axis(b,TRACK,-1) && !syncPanel(b) && m.count==1);
        }
        int bid=decoded[b*10].id;
        CHECK(!axis(a,TRACK,-1) && !syncPanel(a) && m.count==1);
        CHECK(!axis(b,X,310) && !syncPanel(b) && decoded[b*10].id==bid);
        CHECK(!axis(b,TRACK,-1) && !syncPanel(b) && !m.count);
    }
    m.sequence=65534;
    for (int i=0;i<16;i++) CHECK(!down(i%2,i/2,i/2));
    CHECK(decoded[0].id==65535 && decoded[10].id==1);
    CHECK(down(0,8,8));
    CHECK(axis(0,SLOT,10) && axis(1,SLOT,-1));
    CHECK(feed(&m,1,(Event){SYN,DROPPED,0},receive));
    CHECK(axis(0,TRACK,-2));
    CHECK(!axis(0,TRACK,-1) && !syncPanel(0));
    CHECK(down(0,8,0));
    CHECK(!axis(0,TRACK,-1) && !syncPanel(0));
    CHECK(!axis(1,X,1208) && syncPanel(1));
    reject=1;
    CHECK(!axis(1,X,200) && syncPanel(1));
    return 0;
}

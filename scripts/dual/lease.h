// CLOCK_BOOTTIME milliseconds, including suspend. No lease renewal past hard stop.
typedef struct { long deadline, heartbeat; int armed; } Lease;
static Lease waiting(long now) { return (Lease){now+3000,now+3000,0}; }
static int expired(const Lease *l,long now) {
    return now>=l->deadline || now>=l->heartbeat;
}
static int renew(Lease *l,long now,char cmd) {
    if (expired(l,now) || cmd!=(l->armed?'H':'A')) return -1;
    if (!l->armed) {
        l->armed=1;
        l->deadline=now+8000;
    }
    l->heartbeat=now+300;
    return 0;
}

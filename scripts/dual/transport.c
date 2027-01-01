#include <linux/input.h>
#include <linux/uinput.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <signal.h>
#include <fcntl.h>
#include <poll.h>
#include <unistd.h>
#include <time.h>
#include <stdio.h>
#include <string.h>
#include "merge.h"

_Static_assert(ABS_MT_SLOT==SLOT && ABS_MT_TRACKING_ID==TRACK && ABS_MT_POSITION_X==X &&
 ABS_MT_POSITION_Y==Y && SYN_DROPPED==DROPPED && BTN_TOUCH==TOUCH,"evdev codes");
static int output=-1;

static int create(void) {
    output=open("/dev/uinput",O_WRONLY|O_NONBLOCK|O_CLOEXEC);
    if (output<0 || ioctl(output,UI_SET_EVBIT,EV_ABS) ||
        ioctl(output,UI_SET_EVBIT,EV_KEY) || ioctl(output,UI_SET_KEYBIT,BTN_TOUCH) ||
        ioctl(output,UI_SET_PROPBIT,INPUT_PROP_DIRECT)) return -1;
    int codes[]={SLOT,TRACK,X,Y}, maxima[]={TOTAL-1,65535,1223,2911};
    for (int i=0;i<4;i++) {
        struct uinput_abs_setup a={.code=codes[i],.absinfo.maximum=maxima[i]};
        if (ioctl(output,UI_ABS_SETUP,&a)) return -1;
    }
    struct uinput_setup setup={.id={BUS_VIRTUAL,1,134,1},.name="Fold134 Dual Diagnostic"};
    return ioctl(output,UI_DEV_SETUP,&setup) || ioctl(output,UI_DEV_CREATE) ? -1:0;
}

#if defined(REHEARSAL) && defined(CONTROLLED_WINDOW)
#error Rehearsal must never include the input transport
#endif
#if defined(REHEARSAL) || defined(CONTROLLED_WINDOW)
#include "lease.h"
static long millis(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_BOOTTIME,&ts)) _exit(8);
    return ts.tv_sec*1000+ts.tv_nsec/1000000;
}

#endif
#ifdef REHEARSAL
// Only register a zero-event touchscreen. No physical input descriptors.
static int rehearse(void) {
    Lease l=waiting(millis());
    struct pollfd pipe={0,POLLIN,0};
    for (;;) {
        if (poll(&pipe,1,25)<0 || expired(&l,millis())) return 3;
        if (pipe.revents & ~POLLIN) return 4;
        if (pipe.revents) {
            char cmd;
            if (read(0,&cmd,1)!=1 || cmd=='S') return 0;
            if (renew(&l,millis(),cmd)) return 5;
        }
    }
}
#endif
#ifdef CONTROLLED_WINDOW
#include "keygate.h"
#include <stdlib.h>
#include <limits.h>
#include <sys/sysmacros.h>

// Never accept a virtual key device or a key event from the UI/Binder channel.
static int physicalKeys(void) {
    int found=-1;
    for (int i=0;i<64;i++) {
        char path[128],real[PATH_MAX],name[128]={0};
        snprintf(path,sizeof(path),"/sys/class/input/event%d/device",i);
        if (!realpath(path,real) || strncmp(real,"/sys/devices/platform/",22) ||
            !strstr(real,"gpio-keys")) continue;
        snprintf(path,sizeof(path),"/dev/input/event%d",i);
        int fd=open(path,O_RDONLY|O_NONBLOCK|O_CLOEXEC|O_NOFOLLOW);
        struct stat st;
        unsigned char bits[KEY_MAX/8+1]={0};
        if (fd<0 || fstat(fd,&st) || !S_ISCHR(st.st_mode) ||
            ioctl(fd,EVIOCGNAME(sizeof(name)-1),name)<0 || strcmp(name,"gpio-keys") ||
            ioctl(fd,EVIOCGBIT(EV_KEY,sizeof(bits)),bits)<0) return -1;
        snprintf(path,sizeof(path),"/sys/dev/char/%u:%u/device",major(st.st_rdev),minor(st.st_rdev));
        char actual[PATH_MAX];
        if (!realpath(path,actual) || strcmp(real,actual)) return -1;
        if (!(bits[KEY_VOLUMEUP/8]&(1<<(KEY_VOLUMEUP%8))) ||
            !(bits[KEY_VOLUMEDOWN/8]&(1<<(KEY_VOLUMEDOWN%8)))) { close(fd); continue; }
        if (found>=0 || ioctl(fd,EVIOCGKEY(sizeof(bits)),bits)<0 ||
            bits[KEY_VOLUMEUP/8]&(1<<(KEY_VOLUMEUP%8)) ||
            bits[KEY_VOLUMEDOWN/8]&(1<<(KEY_VOLUMEDOWN%8))) return -1;
        found=fd;
    }
    return found;
}

static int emit(const Event *e,int n) {
    struct input_event report[2+4*SLOTS]={0};
    for (int i=0;i<n;i++) {
        report[i].type=e[i].type;
        report[i].code=e[i].code;
        report[i].value=e[i].value;
    }
    ssize_t size=n*sizeof(*report);
    return write(output,report,size)==size ? 0:-1;
}

static int prepare(int p,int fd,Merge *m) {
    char name[128]={0};
    if (ioctl(fd,EVIOCGNAME(sizeof(name)-1),name)<0 ||
        !strcasestr(name,p?"goodix":"synaptics")) return -1;
    int codes[]={SLOT,TRACK,X,Y}, maxima[]={9,65535,p?1207:1223,p?1391:2911};
    for (int k=0;k<4;k++) {
        struct input_absinfo range;
        if (ioctl(fd,EVIOCGABS(codes[k]),&range) || range.minimum ||
            range.maximum!=maxima[k]) return -1;
        if (!k) {
            if ((unsigned)range.value>=SLOTS) return -1;
            m->slot[p]=range.value;
            continue;
        }
        int values[SLOTS+1]={codes[k]};
        if (ioctl(fd,EVIOCGMTSLOTS(sizeof(values)),values)) return -1;
        for (int i=0;i<SLOTS;i++) {
            Contact *c=&m->input[p*SLOTS+i];
            if (k==1 && values[i+1]!=-1) return -1;
            if (k==2) c->x=values[i+1];
            if (k==3) c->y=values[i+1];
        }
    }
    struct pollfd check={fd,POLLIN,0};
    return poll(&check,1,0)==0?0:-1;
}

// stdin must be a private supervisor pipe. No command-line flag can arm
// the registration-only build. All fds belong to this short-lived process.
static int window(void) {
    struct stat st;
    if (fstat(0,&st) || !S_ISFIFO(st.st_mode) || fstat(1,&st) ||
        !S_ISFIFO(st.st_mode) || fcntl(1,F_SETFL,O_NONBLOCK)<0) return 2;
    Merge m={0};
    struct pollfd fds[]={{0,POLLIN,0},{-1,POLLIN,0},{-1,POLLIN,0},{-1,POLLIN,0}};
    KeyGate gate={0};
    Lease lease=waiting(millis());
    for (;;) {
        if (poll(fds,4,20)<0 || expired(&lease,millis())) return 3;
        for (int i=0;i<4;i++) if (fds[i].revents & ~POLLIN) return 4;
        if (fds[0].revents) {
            char cmd;
            if (read(0,&cmd,1)!=1 || cmd=='S') return 0;
            if (renew(&lease,millis(),cmd)) return 5;
            if (cmd=='A') {
                fds[3].fd=physicalKeys();
                if (fds[3].fd<0 || write(1,"K",1)!=1) return 13;
            }
        }
        if (fds[3].revents) {
            struct input_event keys[16];
            ssize_t size=read(fds[3].fd,keys,sizeof(keys));
            if (size<=0 || size%sizeof(*keys)) return 14;
            int confirmed=0;
            for (unsigned i=0;i<size/sizeof(*keys);i++) {
                struct input_event e=keys[i];
                if (e.type==EV_SYN && e.code==SYN_DROPPED) return 14;
                if (e.type!=EV_KEY) continue;
                if (e.code!=KEY_VOLUMEUP && e.code!=KEY_VOLUMEDOWN) return 14;
                confirmed=keyEdge(&gate,e.code==KEY_VOLUMEUP,e.value,millis());
                if (confirmed<0) return 14;
            }
            if (confirmed) {
                // Require a fresh owner pulse and a quiet emergency channel at takeover.
                if (expired(&lease,millis()) || poll(&fds[3],1,0)!=0) return 14;
                for (int p=0;p<2;p++) {
                    int fd=open(p?"/dev/input/event8":"/dev/input/event7",O_RDONLY|O_NONBLOCK|O_CLOEXEC|O_NOFOLLOW);
                    fds[p+1].fd=fd;
                    if (fd<0 || prepare(p,fd,&m)) return 6;
                }
                for (int p=0;p<2;p++) {
                    int fd=fds[p+1].fd;
                    if (expired(&lease,millis()) || ioctl(fd,EVIOCGRAB,1) || prepare(p,fd,&m)) return 7;
                }
                if (write(1,"L",1)!=1) return 12;
            }
        }

        for (int p=0;p<2;p++) if (fds[p+1].revents) {
            struct input_event batch[64];
            ssize_t bytes=read(fds[p+1].fd,batch,sizeof(batch));
            if (bytes<=0 || bytes%sizeof(*batch)) return 9;
            for (unsigned i=0;i<bytes/sizeof(*batch);i++) {
                if (expired(&lease,millis())) return 3;
                struct input_event e=batch[i];
                if (feed(&m,p,(Event){e.type,e.code,e.value},emit)) return 10;
            }
        }
    }
}
#endif

int main(int argc,char **argv) {
    if (argc!=2) return 2;
    int probe=!strcmp(argv[1],"--register-only");
#ifdef REHEARSAL
    if (strcmp(argv[1],"--rehearse")) return 2;
#elif !defined(CONTROLLED_WINDOW)
    if (!probe) return 2;
#else
    if (!probe && strcmp(argv[1],"--supervised")) return 2;
#endif
    pid_t parent=getppid();
    if (parent<=1 || prctl(PR_SET_PDEATHSIG,SIGKILL) || getppid()!=parent) return 3;
    signal(SIGALRM,SIG_DFL);
    alarm(probe?4:12);
    if (create()) { perror("registration"); return 1; }
    int result=0;
    if (probe) {
        puts("REGISTERED (zero events)");
        fflush(stdout);
        sleep(3);
    }
#ifdef REHEARSAL
    else result=rehearse();
#elif defined(CONTROLLED_WINDOW)
    else result=window();
#endif
    // On abort remove the entire input device. A synthetic final UP could
    // activate the item under a finger. Process exit releases both grabs.
    if (ioctl(output,UI_DEV_DESTROY)) result=11;
    close(output);
    return result;
}

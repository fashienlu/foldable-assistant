#include <linux/input.h>
#include <linux/uinput.h>
#include <sys/ioctl.h>
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>
#include <stdio.h>
#include <string.h>

static int axis(int fd,int code,int max) {
 struct uinput_abs_setup a={0}; a.code=code; a.absinfo.minimum=0; a.absinfo.maximum=max;
 return ioctl(fd,UI_ABS_SETUP,&a);
}
static void probe_evdev(const char *path,const char *label) {
 int fd=open(path,O_RDONLY|O_NONBLOCK|O_CLOEXEC);
 if(fd<0) {printf("%s OPEN_FAIL errno=%d\n",label,errno);return;}
 int v=0;
 struct input_absinfo slots={0};
 int a=ioctl(fd,EVIOCGVERSION,&v), b=ioctl(fd,EVIOCGABS(ABS_MT_SLOT),&slots);
 printf("%s OPEN_OK evdev=%s slots=%d\n",label,a==0?"yes":"no",b==0?slots.maximum+1:0);
 close(fd);
}
int main(int argc,char **argv) {
 if(argc==3) {probe_evdev(argv[1],"front");probe_evdev(argv[2],"rear");}
 int fd=open("/dev/uinput",O_WRONLY|O_NONBLOCK|O_CLOEXEC);
 if(fd<0) {perror("uinput open");return 1;}
 int ver=0;
 if(ioctl(fd,UI_GET_VERSION,&ver)<0) {perror("UI_GET_VERSION");close(fd);return 2;}
 printf("uinput version=%d\n",ver);
 int r=0;
 r|=ioctl(fd,UI_SET_EVBIT,EV_ABS);
 r|=ioctl(fd,UI_SET_EVBIT,EV_KEY);
 r|=ioctl(fd,UI_SET_KEYBIT,BTN_TOUCH);
 r|=ioctl(fd,UI_SET_PROPBIT,INPUT_PROP_DIRECT);
 r|=axis(fd,ABS_MT_SLOT,9);
 r|=axis(fd,ABS_MT_TRACKING_ID,65535);
 r|=axis(fd,ABS_MT_POSITION_X,1223);
 r|=axis(fd,ABS_MT_POSITION_Y,2911);
 struct uinput_setup setup={0};
 setup.id.bustype=BUS_VIRTUAL;setup.id.vendor=0x1;setup.id.product=0x1;
 snprintf(setup.name,sizeof setup.name,"Foldable capability probe");
 r|=ioctl(fd,UI_DEV_SETUP,&setup);
 if(r<0) {perror("uinput setup");close(fd);return 3;}
 puts("UINPUT_SETUP_OK (no device registered, no events injected)");
 close(fd);
 return 0;
}

// Own a normal shared mixer session; FAST/MMAP can bypass the DP insert.
#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <cstdint>
#include <ctime>
#include <new>
#include <algorithm>
#include <atomic>
struct FoliaOutput {
 AAudioStream* stream=nullptr;void* owner;
 int device=0,burst=0,buffer=0,capacity=0,xruns=0,power_save=0;
 std::atomic<bool> closing{false};
 void(*render)(void*,float*,int,int,long long);void(*error)(void*,int);
};
extern "C" void* folia_output_open(void* owner,void(*render)(void*,float*,int,int,long long),void(*error)(void*,int),int* session){
 auto* p=new(std::nothrow) FoliaOutput{};if(!p)return nullptr;p->owner=owner;p->render=render;p->error=error;
 AAudioStreamBuilder* b=nullptr;if(AAudio_createStreamBuilder(&b)!=AAUDIO_OK){delete p;return nullptr;}
 AAudioStreamBuilder_setDirection(b,AAUDIO_DIRECTION_OUTPUT);
 AAudioStreamBuilder_setSampleRate(b,48000);AAudioStreamBuilder_setChannelCount(b,2);
 AAudioStreamBuilder_setFormat(b,AAUDIO_FORMAT_PCM_FLOAT);
 AAudioStreamBuilder_setSharingMode(b,AAUDIO_SHARING_MODE_SHARED);
 AAudioStreamBuilder_setPerformanceMode(b,AAUDIO_PERFORMANCE_MODE_NONE);
 // 老机型默认容量常常只有 burst×2~4（192 帧 ×4 = 16ms），回调被系统抖一下就是一次断音。
 // 先要求一块更大的缓冲容量，后面才谈得上把 buffer 设大。
 AAudioStreamBuilder_setBufferCapacityInFrames(b,5760);
 // Session/usage are API 28. Resolve dynamically to keep API 26/27 loadable.
 auto setSession=reinterpret_cast<void(*)(AAudioStreamBuilder*,int)>(dlsym(RTLD_DEFAULT,"AAudioStreamBuilder_setSessionId"));
 auto getSession=reinterpret_cast<int(*)(AAudioStream*)>(dlsym(RTLD_DEFAULT,"AAudioStream_getSessionId"));
 auto setUsage=reinterpret_cast<void(*)(AAudioStreamBuilder*,int)>(dlsym(RTLD_DEFAULT,"AAudioStreamBuilder_setUsage"));
 auto setContent=reinterpret_cast<void(*)(AAudioStreamBuilder*,int)>(dlsym(RTLD_DEFAULT,"AAudioStreamBuilder_setContentType"));
 if(setSession&&getSession)setSession(b,0); // AAUDIO_SESSION_ID_ALLOCATE
 if(setUsage)setUsage(b,1);if(setContent)setContent(b,2); // MEDIA / MUSIC
 AAudioStreamBuilder_setDataCallback(b,[](AAudioStream* stream,void* user,void* data,int32_t frames)->aaudio_data_callback_result_t{
  auto* p=static_cast<FoliaOutput*>(user);if(p->closing.load(std::memory_order_acquire))return AAUDIO_CALLBACK_RESULT_STOP;
  int64_t framePos=0,nanos=0;
  // 硬件真正播到的位置。缓冲区里还没播的那一段不能算进播放进度，否则 UI（歌词/进度）会按
  // “已写入”跑，缓冲区一大就整体超前一大截。拿不到就传 -1，Rust 那边保持上次值。
  const long long readPos=AAudioStream_getTimestamp(stream,CLOCK_MONOTONIC,&framePos,&nanos)==AAUDIO_OK?static_cast<long long>(framePos):-1;
  p->render(p->owner,static_cast<float*>(data),frames,AAudioStream_getDeviceId(stream),readPos);return AAUDIO_CALLBACK_RESULT_CONTINUE;
 },p);
 AAudioStreamBuilder_setErrorCallback(b,[](AAudioStream*,void* user,aaudio_result_t code){auto* p=static_cast<FoliaOutput*>(user);if(!p->closing.load(std::memory_order_acquire))p->error(p->owner,code);},p);
 auto result=AAudioStreamBuilder_openStream(b,&p->stream);AAudioStreamBuilder_delete(b);
 if(result!=AAUDIO_OK){delete p;return nullptr;}
 *session=getSession?getSession(p->stream):0;
 if(AAudioStream_getSampleRate(p->stream)!=48000||AAudioStream_getChannelCount(p->stream)!=2||AAudioStream_getFormat(p->stream)!=AAUDIO_FORMAT_PCM_FLOAT||(setSession&&*session<=0)){
  AAudioStream_close(p->stream);delete p;return nullptr;
 }
 p->device=AAudioStream_getDeviceId(p->stream);
 p->burst=std::max(1,AAudioStream_getFramesPerBurst(p->stream));
 p->capacity=std::max(p->burst,AAudioStream_getBufferCapacityInFrames(p->stream));
 p->buffer=AAudioStream_setBufferSizeInFrames(p->stream,std::min(p->capacity,std::max(p->burst*3,4080)));
 if(p->buffer<0)p->buffer=AAudioStream_getBufferSizeInFrames(p->stream);
 return p;
}
extern "C" int folia_output_start(void* p){return AAudioStream_requestStart(static_cast<FoliaOutput*>(p)->stream);}
extern "C" int folia_output_pause(void* p){return AAudioStream_requestPause(static_cast<FoliaOutput*>(p)->stream);}
extern "C" void folia_output_close(void* raw){auto* p=static_cast<FoliaOutput*>(raw);p->closing.store(true,std::memory_order_release);AAudioStream_requestStop(p->stream);AAudioStream_close(p->stream);delete p;}

// Called only on the control thread. Never resize buffers, allocate or lock in the callback.
extern "C" void folia_output_set_power_save(void* raw,int enable){
 auto* p=static_cast<FoliaOutput*>(raw);if(p->closing.load())return;
 const int next=enable?1:0;
 if(p->power_save==next)return;
 p->power_save=next;
 const int target=next
  ?std::min(p->capacity,std::max(p->burst*16,4608))
  :std::min(p->capacity,std::max(p->burst*3,1536));
 const int result=AAudioStream_setBufferSizeInFrames(p->stream,target);
 if(result>0)p->buffer=result;
}

// Called only on the control thread. Never resize buffers, allocate or lock in the callback.
extern "C" void folia_output_maintain(void* raw){
 auto* p=static_cast<FoliaOutput*>(raw);if(p->closing.load())return;
 // 只读数。播放中调 setBufferSizeInFrames 会让 AAudio 重新分配缓冲，正好在断流的那一拍
 // 再补一次断音，越修越卡（ogg 短块包最容易踩到）。缓冲大小只在开关熄屏模式时变。
 const int count=AAudioStream_getXRunCount(p->stream);
 if(count>=0)p->xruns=count;
}

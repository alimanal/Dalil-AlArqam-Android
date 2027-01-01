/*
 * ZIP Deflate64 (method 9) streaming decoder using Microsoft InflateLib.
 * See app/src/main/cpp/inflatelib/LICENSE for license.
 */
#include <jni.h>
#include <algorithm>
#include <cctype>
#include <cerrno>
#include <cstdint>
#include <limits>
#include <new>
#include <string>
#include <array>
#include <atomic>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <thread>
#include <utility>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>
#include <vector>
#include <zlib.h>
#include "inflatelib.h"
#include "rar.hpp"
#include "sha256.hpp"
static_assert(sizeof(off_t)>=8,"ZIP reader requires 64-bit offsets.");
namespace {
constexpr size_t B=8U*1024U*1024U;
constexpr uint64_t PROGRESS_INTERVAL=32ULL*1024ULL*1024ULL;
constexpr uint32_t EOCD=0x06054b50U,LOC64=0x07064b50U,EOCD64=0x06064b50U,CEN=0x02014b50U,LOC=0x04034b50U;
struct E{std::string name;uint16_t method=0,flags=0;uint32_t crc=0;uint64_t csize=0,usize=0,offset=0;};
uint16_t r16(const unsigned char*p){return uint16_t(p[0])|(uint16_t(p[1])<<8U);}
uint32_t r32(const unsigned char*p){return uint32_t(p[0])|(uint32_t(p[1])<<8U)|(uint32_t(p[2])<<16U)|(uint32_t(p[3])<<24U);}
uint64_t r64(const unsigned char*p){return uint64_t(r32(p))|(uint64_t(r32(p+4))<<32U);}
bool readAt(int fd,void*dst,size_t n,uint64_t off){
 if(off>uint64_t(std::numeric_limits<off_t>::max())||n>uint64_t(std::numeric_limits<off_t>::max())-off)return false;
 auto*p=(unsigned char*)dst;size_t done=0;while(done<n){ssize_t x=pread(fd,p+done,n-done,off_t(off+done));if(x<0&&errno==EINTR)continue;if(x<=0)return false;done+=size_t(x);}return true;
}
bool writeAll(int fd,const unsigned char*p,size_t n){size_t done=0;while(done<n){ssize_t x=write(fd,p+done,n-done);if(x<0&&errno==EINTR)continue;if(x<=0)return false;done+=size_t(x);}return true;}
bool safeName(const std::string&s){
 if(s.empty()||s.find('\0')!=std::string::npos)return false;std::string n=s;std::replace(n.begin(),n.end(),'\\','/');
 if(n[0]=='/'||n.find(':')!=std::string::npos)return false;size_t b=0;while(b<=n.size()){size_t e=n.find('/',b);std::string part=n.substr(b,e==std::string::npos?std::string::npos:e-b);if(part==".."||part==".")return false;if(e==std::string::npos)break;b=e+1;}return true;
}
bool isDb(const std::string&s){size_t slash=s.find_last_of("/\\");std::string base=slash==std::string::npos?s:s.substr(slash+1);size_t dot=base.find_last_of('.');if(dot==std::string::npos)return false;std::string ext=base.substr(dot+1);std::transform(ext.begin(),ext.end(),ext.begin(),[](unsigned char c){return char(std::tolower(c));});return ext=="db"||ext=="sqlite"||ext=="sqlite3";}
bool isRegular(const std::string&n,uint32_t attr){uint16_t mode=uint16_t(attr>>16U),type=uint16_t(mode&0170000U);if(type)return type==0100000U;return !(attr&0x10U)&&(n.empty()||(n.back()!='/'&&n.back()!='\\'));}
int locate(int fd,bool dbOnly,E&out){
 struct stat st{};
 if(fstat(fd,&st)||!S_ISREG(st.st_mode)||st.st_size<0)return -2;
 if(st.st_size<22)return -30;
 uint64_t size=uint64_t(st.st_size);
 size_t tn=size_t(std::min<uint64_t>(size,65557));
 std::vector<unsigned char>tail(tn);
 uint64_t to=size-tn;
 if(!readAt(fd,tail.data(),tn,to))return -2;
 int64_t ei=-1;
 for(int64_t i=int64_t(tn)-22;i>=0;--i){
  auto*p=tail.data()+i;
  if(r32(p)==EOCD&&uint64_t(i)+22U+r16(p+20)==tn){ei=i;break;}
 }
 if(ei<0)return -31;
 auto*e=tail.data()+ei;
 uint64_t eo=to+uint64_t(ei);
 if(r16(e+4)||r16(e+6))return -32;
 uint64_t count=r16(e+10),cs=r32(e+12),co=r32(e+16);
 bool z64=count==0xffffULL||r16(e+8)==0xffffU||cs==0xffffffffULL||co==0xffffffffULL;
 uint64_t zip64Offset=0,locatorOffset=0;
 if(z64){
  // The locator is normally adjacent to EOCD. Search backwards in the bounded
  // tail if that exact position is not used, and validate the pointed ZIP64 EOCD.
  int64_t locatorIndex=-1;
  unsigned char h[56]{};
  const int64_t firstLocator=int64_t(ei)-20;
  for(int64_t i=firstLocator;i>=0;--i){
   const unsigned char* candidate=tail.data()+i;
   if(r32(candidate)!=LOC64)continue;
   if(uint64_t(i)+20ULL>uint64_t(ei))continue;
   const uint32_t totalDisks=r32(candidate+16);
   if(r32(candidate+4)!=0U||totalDisks>1U)continue;
   const uint64_t candidateOffset=r64(candidate+8);
   const uint64_t candidateLocatorOffset=to+uint64_t(i);
   if(candidateOffset>candidateLocatorOffset||candidateLocatorOffset-candidateOffset<56ULL)continue;
   if(!readAt(fd,h,56,candidateOffset))continue;
   const uint64_t candidateRecordSize=r64(h+4);
   if(r32(h)!=EOCD64||candidateRecordSize<44ULL||r32(h+16)||r32(h+20))continue;
   if(candidateRecordSize!=candidateLocatorOffset-candidateOffset-12ULL)continue;
   locatorIndex=i;
   locatorOffset=candidateLocatorOffset;
   zip64Offset=candidateOffset;
   break;
  }
  if(locatorIndex<0)return -33;
  const uint64_t recordSize=r64(h+4);
  if(zip64Offset>locatorOffset||locatorOffset-zip64Offset<56ULL||recordSize<44ULL)return -34;
  uint64_t diskCount=r64(h+24);
  count=r64(h+32);
  if(diskCount!=count)return -35;
  cs=r64(h+40);
  co=r64(h+48);
 }else if(r16(e+8)!=r16(e+10))return -32;
 const uint64_t directoryLimit=z64?zip64Offset:eo;
 if(count>1000000ULL||co>directoryLimit||cs>directoryLimit-co)return -36;
 uint64_t cur=co,end=co+cs;
 bool found=false;
 for(uint64_t i=0;i<count;i++){
  unsigned char h[46];
  if(cur>end||end-cur<46)return -37;
  if(!readAt(fd,h,46,cur))return -2;
  if(r32(h)!=CEN)return -37;
  uint16_t nl=r16(h+28),xl=r16(h+30),cl=r16(h+32);
  uint64_t vl=uint64_t(nl)+xl+cl;
  if(vl>end-cur-46)return -38;
  std::vector<unsigned char>v(size_t(nl)+xl);
  if(!v.empty()&&!readAt(fd,v.data(),v.size(),cur+46))return -2;
  std::string name;
  if(nl)name.assign((const char*)v.data(),nl);
  uint64_t us=r32(h+24),csz=r32(h+20),off=r32(h+42);
  uint32_t disk=r16(h+34);
  bool pu=us==0xffffffffULL,pc=csz==0xffffffffULL,po=off==0xffffffffULL,pd=disk==0xffffU,has=false;
  size_t x=nl,xEnd=x+xl;
  while(x<xEnd){
   if(xEnd-x<4)return -39;
   uint16_t id=r16(v.data()+x),len=r16(v.data()+x+2);
   x+=4;
   if(len>xEnd-x)return -39;
   if(id==1){
    has=true;
    size_t q=x,qEnd=x+len;
    auto get=[&](uint64_t&n){
     if(q>qEnd||qEnd-q<8)return false;
     n=r64(v.data()+q);q+=8;return true;
    };
    if(pu&&!get(us))return -40;
    if(pc&&!get(csz))return -40;
    if(po&&!get(off))return -40;
    if(pd){
     if(q>qEnd||qEnd-q<4)return -40;
     disk=r32(v.data()+q);
    }
    break;
   }
   x+=len;
  }
  if((pu||pc||po||pd)&&!has)return -40;
  bool reg=isRegular(name,r32(h+38));
  bool candidate=dbOnly?isDb(name):reg;
  if(candidate){
   if(dbOnly&&!safeName(name))return -4;
   if(!reg){if(dbOnly)return -4;}
   else if(!found){
    uint16_t flags=r16(h+8);
    if(dbOnly&&(flags&(1U|0x40U|0x2000U)))return -5;
    if(disk)return -41;
    out.name=name;out.method=r16(h+10);out.flags=flags;out.crc=r32(h+16);
    out.csize=csz;out.usize=us;out.offset=off;found=true;
   }else if(dbOnly)return -12;
  }
  cur+=46+vl;
 }
 if(!found)return -9;
 if(out.usize>uint64_t(INT64_MAX)||out.csize>uint64_t(INT64_MAX)||out.offset>size)return -8;
 return 0;
}
int forwardLocalHeaderMethod(int fd,bool db){
 struct stat st{};
 if(fstat(fd,&st)||!S_ISREG(st.st_mode)||st.st_size<30)return -31;
 unsigned char h[30];
 if(!readAt(fd,h,30,0))return -2;
 if(r32(h)!=LOC)return -31;
 const uint16_t flags=r16(h+6),method=r16(h+8),nameLength=r16(h+26),extraLength=r16(h+28);
 if(flags&(1U|0x40U|0x2000U))return -5;
 const uint64_t headerSize=30ULL+nameLength+extraLength;
 if(headerSize>uint64_t(st.st_size))return -42;
 std::vector<unsigned char>nameBytes(nameLength);
 if(nameLength&&!readAt(fd,nameBytes.data(),nameLength,30ULL))return -2;
 std::string name;
 if(nameLength)name.assign((const char*)nameBytes.data(),nameLength);
 if(db&&(!safeName(name)||!isRegular(name,0U)||!isDb(name)))return -9;
 return int(method);
}
int getMethod(int fd,bool db){
 E e;
 int s=locate(fd,db,e);
 if(!s)return int(e.method);
 // Preserve the manual central-directory parser as authoritative, but allow
 // libarchive to handle standard ZIPs when the trailing EOCD/ZIP64 form varies.
 int fallback=forwardLocalHeaderMethod(fd,db);
 return fallback>=0?fallback:s;
}
int getCentralDirectoryMethodForTest(int fd,bool db){E e;int s=locate(fd,db,e);return s?s:int(e.method);}
struct Guard{inflatelib_stream s{};bool ok=false;~Guard(){if(ok)inflatelib_destroy(&s);}};
template<class T>
class BoundedQueue {
 public:
  explicit BoundedQueue(size_t capacity):capacity_(capacity){}
  bool push(T value){
   std::unique_lock<std::mutex> lock(mutex_);
   writable_.wait(lock,[&]{return closed_||items_.size()<capacity_;});
   if(closed_)return false;
   items_.push_back(std::move(value));
   readable_.notify_one();
   return true;
  }
  bool pop(T& value){
   std::unique_lock<std::mutex> lock(mutex_);
   readable_.wait(lock,[&]{return closed_||!items_.empty();});
   if(items_.empty())return false;
   value=std::move(items_.front());
   items_.pop_front();
   writable_.notify_one();
   return true;
  }
  void close(){
   std::lock_guard<std::mutex> lock(mutex_);
   closed_=true;
   readable_.notify_all();
   writable_.notify_all();
  }
  void abort(){
   std::lock_guard<std::mutex> lock(mutex_);
   closed_=true;
   items_.clear();
   readable_.notify_all();
   writable_.notify_all();
  }
 private:
  const size_t capacity_;
  std::mutex mutex_;
  std::condition_variable readable_,writable_;
  std::deque<T> items_;
  bool closed_=false;
};

int reserveOutputFile(int fd,uint64_t bytes){
 if(bytes==0)return 0;
 if(bytes>uint64_t(INT64_MAX))return -8;
 const off_t length=static_cast<off_t>(bytes);
 int reserveStatus=0;
 do { reserveStatus=::posix_fallocate(fd,0,length); } while(reserveStatus==EINTR);
 if(reserveStatus==0)return 0;
 if(reserveStatus==ENOSYS||reserveStatus==EOPNOTSUPP||reserveStatus==EINVAL){
  return ::ftruncate(fd,length)==0?0:-7;
 }
 errno=reserveStatus;
 return -7;
}

bool writeAt(int fd,const unsigned char*data,size_t length,uint64_t offset){
 if(offset>uint64_t(std::numeric_limits<off_t>::max())||
    length>uint64_t(std::numeric_limits<off_t>::max())-offset)return false;
 size_t done=0;
 while(done<length){
  const ssize_t written=::pwrite(fd,data+done,length-done,static_cast<off_t>(offset+done));
  if(written<0&&errno==EINTR)continue;
  if(written<=0)return false;
  done+=static_cast<size_t>(written);
 }
 return true;
}

int notifyProgress(JavaVM*vm,jobject listener,jmethodID method,uint64_t bytes){
 if(listener==nullptr||method==nullptr)return 0;
 JNIEnv*env=nullptr;
 bool attached=false;
 const jint state=vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6);
 if(state==JNI_EDETACHED){
  if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)return -13;
  attached=true;
 }else if(state!=JNI_OK)return -13;
 env->CallVoidMethod(listener,method,static_cast<jlong>(bytes));
 int result=0;
 if(env->ExceptionCheck()){
  jthrowable thrown=env->ExceptionOccurred();
  env->ExceptionClear();
  jclass cancellation=env->FindClass("java/util/concurrent/CancellationException");
  if(thrown!=nullptr)result=(cancellation!=nullptr&&env->IsInstanceOf(thrown,cancellation))?-13:-15;
  if(cancellation!=nullptr)env->DeleteLocalRef(cancellation);
  if(thrown!=nullptr)env->DeleteLocalRef(thrown);
  if(env->ExceptionCheck())env->ExceptionClear();
 }
 if(attached)vm->DetachCurrentThread();
 return result;
}

int decode(JNIEnv*env,int in,int out,jobject listener,bool db,jbyteArray digest,jlong*result,uint64_t maxOutputBytes=0){
 if(in<0||out<0||!digest||env->GetArrayLength(digest)<SHA256_DIGEST_SIZE)return -1;
 E e;int locateStatus=locate(in,db,e);if(locateStatus)return locateStatus;
 if(e.method!=0&&e.method!=8&&e.method!=9)return -14;
 struct stat st{};if(fstat(in,&st)||st.st_size<0)return -2;
 unsigned char lh[30];if(!readAt(in,lh,30,e.offset))return -2;if(r32(lh)!=LOC)return -42;
 uint16_t flags=r16(lh+6);if(flags&(1U|0x40U|0x2000U))return -5;if(!(flags&8U)&&flags!=e.flags)return -43;
 if(r16(lh+8)!=e.method)return -42;
 uint16_t nl=r16(lh+26),xl=r16(lh+28);uint64_t data=e.offset+30ULL+nl+xl,size=uint64_t(st.st_size);
 if(data<e.offset||data>size||e.csize>size-data)return -44;
 std::vector<unsigned char>ln(nl);if(nl&&!readAt(in,ln.data(),nl,e.offset+30))return -2;
 std::string local;if(nl)local.assign((char*)ln.data(),nl);if(local!=e.name)return -45;
 if(::lseek(out,0,SEEK_SET)<0||::ftruncate(out,0)!=0)return -7;
 const uint64_t reservation=maxOutputBytes>0?std::min(e.usize,maxOutputBytes):e.usize;
 const int reserveStatus=reserveOutputFile(out,reservation);if(reserveStatus!=0)return reserveStatus;
 JavaVM*vm=nullptr;if(env->GetJavaVM(&vm)!=JNI_OK)return -13;
 jobject globalListener=nullptr;jmethodID progressMethod=nullptr;
 if(listener!=nullptr){
  globalListener=env->NewGlobalRef(listener);if(globalListener==nullptr)return -10;
  jclass listenerClass=env->GetObjectClass(listener);
  if(listenerClass!=nullptr)progressMethod=env->GetMethodID(listenerClass,"onProgress","(J)V");
  if(listenerClass!=nullptr)env->DeleteLocalRef(listenerClass);
  if(progressMethod==nullptr||env->ExceptionCheck()){
   if(env->ExceptionCheck())env->ExceptionClear();
   env->DeleteGlobalRef(globalListener);
   return -13;
  }
 }

 BoundedQueue<std::vector<unsigned char>> compressed(2),decompressed(2);
 std::atomic<int> pipelineError{0};
 std::atomic<bool> stopReader{false};
 auto fail=[&](int code){
  int expected=0;
  pipelineError.compare_exchange_strong(expected,code);
  stopReader.store(true);
  compressed.abort();
  decompressed.abort();
 };
 uint64_t consumed=0,decodedBytes=0,writtenBytes=0;
 uint32_t finalCrc=0;
 std::array<unsigned char,SHA256_DIGEST_SIZE> finalHash{};

 auto readerBody=[&](){
  try{
   uint64_t offset=0;
   while(offset<e.csize&&!stopReader.load()){
    const size_t amount=static_cast<size_t>(std::min<uint64_t>(B,e.csize-offset));
    std::vector<unsigned char> block(amount);
    if(!readAt(in,block.data(),amount,data+offset)){fail(-2);break;}
    if(!compressed.push(std::move(block)))break;
    offset+=amount;
   }
  }catch(const std::bad_alloc&){fail(-10);}catch(...){fail(-11);}
  compressed.close();
 };

 auto writerBody=[&](){
  sha256_context hash{};sha256_init(&hash);
  uLong crc=::crc32(0L,Z_NULL,0);
  uint64_t written=0,nextProgress=PROGRESS_INTERVAL;
  try{
   std::vector<unsigned char> block;
   while(decompressed.pop(block)){
    if(block.empty())continue;
    if(written>uint64_t(INT64_MAX)-block.size()){fail(-8);break;}
    if(!writeAt(out,block.data(),block.size(),written)){fail(-7);break;}
    sha256_process(&hash,block.data(),block.size());
    crc=::crc32(crc,block.data(),static_cast<uInt>(block.size()));
    written+=block.size();
    if(globalListener!=nullptr&&written>=nextProgress){
     const int progressStatus=notifyProgress(vm,globalListener,progressMethod,written);
     if(progressStatus!=0){fail(progressStatus);break;}
     nextProgress=written>UINT64_MAX-PROGRESS_INTERVAL?UINT64_MAX:written+PROGRESS_INTERVAL;
    }
   }
  }catch(const std::bad_alloc&){fail(-10);}catch(...){fail(-11);}
  sha256_done(&hash,finalHash.data());
  finalCrc=static_cast<uint32_t>(crc);
  writtenBytes=written;
  if(pipelineError.load()==0&&globalListener!=nullptr&&written>0){
   const int progressStatus=notifyProgress(vm,globalListener,progressMethod,written);
   if(progressStatus!=0)fail(progressStatus);
  }
 };

 auto decompressorBody=[&](){
  auto pushDecoded=[&](std::vector<unsigned char>&& block)->bool{
   const size_t amount=block.size();
   if(decodedBytes>uint64_t(INT64_MAX)-amount){fail(-8);return false;}
   if(!decompressed.push(std::move(block)))return false;
   decodedBytes+=amount;
   return true;
  };
  try{
   if(e.method==0){
    // Stored ZIP entry: the producer bytes are already the decoded output.
    std::vector<unsigned char> inputBlock;
    bool done=false;
    while(!done&&pipelineError.load()==0){
     if(!compressed.pop(inputBlock))break;
     if(maxOutputBytes>0){
      const uint64_t remaining=maxOutputBytes-decodedBytes;
      if(remaining==0)break;
      if(inputBlock.size()>remaining){
       inputBlock.resize(static_cast<size_t>(remaining));
       done=true;
      }
     }
     const size_t amount=inputBlock.size();
     if(!pushDecoded(std::move(inputBlock)))break;
     consumed+=amount;
    }
   }else if(e.method==8){
    struct ZlibGuard {
     z_stream stream{};
     bool initialized=false;
     ~ZlibGuard(){if(initialized)::inflateEnd(&stream);}
    } zlibState;
    if(::inflateInit2(&zlibState.stream,-MAX_WBITS)!=Z_OK){
     fail(-10);
    }else{
     zlibState.initialized=true;
     z_stream& stream=zlibState.stream;
     std::vector<unsigned char> inputBlock;
     std::vector<unsigned char> outputBlock(B);
     bool sourceClosed=false,done=false;
     unsigned stalled=0;
     while(!done&&pipelineError.load()==0){
      if(stream.avail_in==0&&!sourceClosed){
       inputBlock.clear();
       if(!compressed.pop(inputBlock)){
        sourceClosed=true;
       }else{
        stream.next_in=reinterpret_cast<Bytef*>(inputBlock.data());
        stream.avail_in=static_cast<uInt>(inputBlock.size());
       }
      }
      const uint64_t remaining=maxOutputBytes>0?(maxOutputBytes-decodedBytes):uint64_t(B);
      if(maxOutputBytes>0&&remaining==0){done=true;break;}
      const size_t outputCapacity=static_cast<size_t>(std::min<uint64_t>(B,remaining));
      stream.next_out=reinterpret_cast<Bytef*>(outputBlock.data());
      stream.avail_out=static_cast<uInt>(outputCapacity);
      const uLong beforeIn=stream.total_in,beforeOut=stream.total_out;
      const int status=::inflate(&stream,Z_NO_FLUSH);
      const size_t produced=outputCapacity-static_cast<size_t>(stream.avail_out);
      if(produced>0){
       outputBlock.resize(produced);
       if(!pushDecoded(std::move(outputBlock)))break;
       outputBlock=std::vector<unsigned char>(B);
      }
      if(maxOutputBytes>0&&decodedBytes>=maxOutputBytes){done=true;break;}
      if(status==Z_STREAM_END)done=true;
      else if(status!=Z_OK&&status!=Z_BUF_ERROR){fail(-6);break;}
      else if(stream.total_in==beforeIn&&stream.total_out==beforeOut){
       if(sourceClosed||++stalled>1){fail(-6);break;}
      }else stalled=0;
     }
     consumed=static_cast<uint64_t>(stream.total_in);
    }
   }else{
    Guard z;
    if(inflatelib_init(&z.s)!=INFLATELIB_OK){
     fail(-10);
    }else{
     z.ok=true;
     std::vector<unsigned char> inputBlock;
     std::vector<unsigned char> outputBlock(B);
     bool sourceClosed=false,done=false;
     unsigned stalled=0;
     while(!done&&pipelineError.load()==0){
      if(z.s.avail_in==0&&!sourceClosed){
       inputBlock.clear();
       if(!compressed.pop(inputBlock)){
        sourceClosed=true;
       }else{
        z.s.next_in=inputBlock.data();
        z.s.avail_in=static_cast<uintmax_t>(inputBlock.size());
       }
      }
      const uint64_t remaining=maxOutputBytes>0?(maxOutputBytes-decodedBytes):uint64_t(B);
      if(maxOutputBytes>0&&remaining==0){done=true;break;}
      const size_t outputCapacity=static_cast<size_t>(std::min<uint64_t>(B,remaining));
      z.s.next_out=outputBlock.data();
      z.s.avail_out=outputCapacity;
      const uintmax_t beforeIn=z.s.total_in,beforeOut=z.s.total_out;
      const int status=inflatelib_inflate64(&z.s);
      const size_t produced=outputCapacity-static_cast<size_t>(z.s.avail_out);
      if(produced>0){
       outputBlock.resize(produced);
       if(!pushDecoded(std::move(outputBlock)))break;
       outputBlock=std::vector<unsigned char>(B);
      }
      if(maxOutputBytes>0&&decodedBytes>=maxOutputBytes){done=true;break;}
      if(status==INFLATELIB_EOF)done=true;
      else if(status<0){fail(-6);break;}
      else if(z.s.total_in==beforeIn&&z.s.total_out==beforeOut){
       if(sourceClosed||++stalled>1){fail(-6);break;}
      }else stalled=0;
     }
     consumed=static_cast<uint64_t>(z.s.total_in);
    }
   }
  }catch(const std::bad_alloc&){fail(-10);}catch(...){fail(-11);}
  compressed.close();
  decompressed.close();
 };
 std::thread reader,decoder,writer;
 try{
  writer=std::thread(writerBody);
  reader=std::thread(readerBody);
  decoder=std::thread(decompressorBody);
 }catch(...){
  fail(-10);
  if(reader.joinable())reader.join();
  if(decoder.joinable())decoder.join();
  if(writer.joinable())writer.join();
  if(globalListener!=nullptr)env->DeleteGlobalRef(globalListener);
  return -10;
 }
 decoder.join();
 stopReader.store(true);
 compressed.close();
 reader.join();
 decompressed.close();
 writer.join();

 const int error=pipelineError.load();
 if(globalListener!=nullptr)env->DeleteGlobalRef(globalListener);
 if(error!=0)return error;
 const bool prefixOnly=maxOutputBytes>0;
 if(!prefixOnly&&(consumed!=e.csize||decodedBytes!=e.usize||
                  writtenBytes!=e.usize||finalCrc!=e.crc))return -6;
 if(prefixOnly&&writtenBytes>maxOutputBytes)return -6;
 if(::ftruncate(out,static_cast<off_t>(writtenBytes))!=0)return -7;
 env->SetByteArrayRegion(digest,0,SHA256_DIGEST_SIZE,
                         reinterpret_cast<const jbyte*>(finalHash.data()));
 if(env->ExceptionCheck()){env->ExceptionClear();return -13;}
 *result=static_cast<jlong>(writtenBytes);
 return 0;
}
}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipDatabaseCompressionMethod(JNIEnv*,jobject,jint fd){return getMethod(fd,true);}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipDatabaseCentralDirectoryCompressionMethodForTest(JNIEnv*,jobject,jint fd){return getCentralDirectoryMethodForTest(fd,true);}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipFirstRegularEntryCompressionMethod(JNIEnv*,jobject,jint fd){return getMethod(fd,false);}
extern "C" JNIEXPORT jlong JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeExtractParallel(JNIEnv*e,jobject,jint in,jint out,jobject l,jboolean db,jbyteArray d,jlong maxBytes){jlong n=0;if(maxBytes<0)return -1;int s=decode(e,in,out,l,db==JNI_TRUE,d,&n,uint64_t(maxBytes));return s?jlong(s):n;}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeArchiveSizeWidthBits(JNIEnv*,jobject){return jint(sizeof(off_t)*8U);}
extern "C" JNIEXPORT jlong JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipDatabaseUncompressedSize(JNIEnv*,jobject,jint fd){E e;int status=locate(fd,true,e);if(status)return jlong(status);if(e.usize>uint64_t(INT64_MAX))return jlong(-8);return jlong(e.usize);}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipReserveOutput(JNIEnv*,jobject,jint fd,jlong bytes){if(fd<0||bytes<0)return -1;if(::ftruncate(fd,0)!=0)return -7;return reserveOutputFile(fd,uint64_t(bytes));}

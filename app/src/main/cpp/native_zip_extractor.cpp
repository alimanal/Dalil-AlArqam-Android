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
constexpr size_t B=1024U*1024U;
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
int decode(JNIEnv*env,int in,int out,jobject listener,bool db,jbyteArray digest,jlong*result,uint64_t maxOutputBytes=0){
 if(in<0||out<0||!digest||env->GetArrayLength(digest)<SHA256_DIGEST_SIZE)return -1;E e;int s=locate(in,db,e);if(s)return s;if(e.method!=9)return -14;
 struct stat st{};if(fstat(in,&st)||st.st_size<0)return -2;unsigned char lh[30];if(!readAt(in,lh,30,e.offset))return -2;if(r32(lh)!=LOC||r16(lh+8)!=9)return -42;
 uint16_t flags=r16(lh+6);if(flags&(1U|0x40U|0x2000U))return -5;if(!(flags&8U)&&flags!=e.flags)return -43;
 uint16_t nl=r16(lh+26),xl=r16(lh+28);uint64_t data=e.offset+30ULL+nl+xl,size=uint64_t(st.st_size);if(data<e.offset||data>size||e.csize>size-data)return -44;
 std::vector<unsigned char>ln(nl);if(nl&&!readAt(in,ln.data(),nl,e.offset+30))return -2;std::string local;if(nl)local.assign((char*)ln.data(),nl);if(local!=e.name)return -45;
 if(lseek(out,0,SEEK_SET)<0||ftruncate(out,0))return -7;jmethodID pm=nullptr;
 if(listener){jclass c=env->GetObjectClass(listener);if(!c)return -13;pm=env->GetMethodID(c,"onProgress","(J)V");env->DeleteLocalRef(c);if(!pm||env->ExceptionCheck())return -13;}
 try{Guard z;if(inflatelib_init(&z.s)!=INFLATELIB_OK)return -10;z.ok=true;std::vector<unsigned char>ib(B),ob(B);uint64_t fetched=0,written=0,next=B;uLong crc=::crc32(0L,Z_NULL,0);sha256_context hash{};sha256_init(&hash);bool done=false;unsigned stalled=0;
  while(!done){if(!z.s.avail_in&&fetched<e.csize){size_t n=size_t(std::min<uint64_t>(B,e.csize-fetched));if(!readAt(in,ib.data(),n,data+fetched))return -2;fetched+=n;z.s.next_in=ib.data();z.s.avail_in=n;}
   size_t outputCapacity=ob.size();if(maxOutputBytes>0)outputCapacity=size_t(std::min<uint64_t>(outputCapacity,maxOutputBytes-written));z.s.next_out=ob.data();z.s.avail_out=outputCapacity;uintmax_t bi=z.s.total_in,bo=z.s.total_out;int rc=inflatelib_inflate64(&z.s);size_t n=outputCapacity-z.s.avail_out;
   if(n){if(written>uint64_t(INT64_MAX)-n)return -8;if(!writeAll(out,ob.data(),n))return -7;sha256_process(&hash,ob.data(),n);crc=::crc32(crc,ob.data(),uInt(n));written+=n;if(listener&&written>=next){env->CallVoidMethod(listener,pm,jlong(written));if(env->ExceptionCheck())return -13;next=written>UINT64_MAX-B?UINT64_MAX:written+B;}}
   if(maxOutputBytes>0&&written>=maxOutputBytes){done=true;break;}if(rc==INFLATELIB_EOF)done=true;else if(rc<0)return -6;else if(z.s.total_in==bi&&z.s.total_out==bo){if(++stalled>1||(z.s.avail_in==0&&fetched==e.csize))return -6;}else stalled=0;
  }
  if(maxOutputBytes==0&&(z.s.total_in!=e.csize||written!=e.usize||uint32_t(crc)!=e.crc))return -6;unsigned char sum[SHA256_DIGEST_SIZE];sha256_done(&hash,sum);env->SetByteArrayRegion(digest,0,SHA256_DIGEST_SIZE,(jbyte*)sum);if(env->ExceptionCheck())return -13;if(listener){env->CallVoidMethod(listener,pm,jlong(written));if(env->ExceptionCheck())return -13;}*result=jlong(written);return 0;
 }catch(const std::bad_alloc&){return -10;}catch(...){return -11;}
}
}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipDatabaseCompressionMethod(JNIEnv*,jobject,jint fd){return getMethod(fd,true);}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipDatabaseCentralDirectoryCompressionMethodForTest(JNIEnv*,jobject,jint fd){return getCentralDirectoryMethodForTest(fd,true);}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeZipFirstRegularEntryCompressionMethod(JNIEnv*,jobject,jint fd){return getMethod(fd,false);}
extern "C" JNIEXPORT jlong JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeExtractDeflate64(JNIEnv*e,jobject,jint in,jint out,jobject l,jboolean db,jbyteArray d,jlong maxBytes){jlong n=0;if(maxBytes<0)return -1;int s=decode(e,in,out,l,db==JNI_TRUE,d,&n,uint64_t(maxBytes));return s?jlong(s):n;}
extern "C" JNIEXPORT jint JNICALL Java_com_example_domain_importer_NativeZipExtractor_nativeArchiveSizeWidthBits(JNIEnv*,jobject){return jint(sizeof(off_t)*8U);}

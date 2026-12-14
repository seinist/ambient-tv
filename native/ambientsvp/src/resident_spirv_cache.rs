//! Process-local cache of device-independent Naga output. No Vulkan handles
//! or driver binaries are stored. Match the complete transformed shader and
//! entry point; all Naga compilation options are fixed at the caller.
use std::{collections::VecDeque, sync::{Arc, Mutex, OnceLock}};

const MAX_ENTRIES:usize=32;
const MAX_PAYLOAD_BYTES:usize=8*1024*1024;

struct Entry {
    source:String,
    entry:String,
    words:Arc<[u32]>,
    bytes:usize,
}
struct ShaderCache {
    entries:VecDeque<Entry>,
    bytes:usize,
    max_entries:usize,
    max_bytes:usize,
}
impl ShaderCache {
    fn new(max_entries:usize,max_bytes:usize)->Self{
        Self{entries:VecDeque::new(),bytes:0,max_entries,max_bytes}
    }
    fn lookup(&mut self,source:&str,entry:&str)->Option<Arc<[u32]>>{
        let i=self.entries.iter().position(|e|e.entry==entry&&e.source==source)?;
        let hit=self.entries.remove(i)?;
        let words=hit.words.clone();
        self.entries.push_back(hit);
        Some(words)
    }
    fn admit(&mut self,source:String,entry:&str,words:Arc<[u32]>)->Arc<[u32]>{
        // Another thread may have compiled the same source outside the lock.
        if let Some(hit)=self.lookup(&source,entry){return hit;}
        let size=words.len().checked_mul(4)
            .and_then(|n|n.checked_add(source.len()))
            .and_then(|n|n.checked_add(entry.len()));
        let Some(bytes)=size else{return words;};
        if self.max_entries==0||bytes>self.max_bytes||words.is_empty(){return words;}
        while self.entries.len()>=self.max_entries||bytes>self.max_bytes-self.bytes{
            let oldest=self.entries.pop_front().expect("cache accounting");
            self.bytes-=oldest.bytes;
        }
        self.bytes+=bytes;
        self.entries.push_back(Entry{source,entry:entry.into(),words:words.clone(),bytes});
        words
    }
}

fn cached_compile(cache:&Mutex<ShaderCache>,source:String,entry:&str,
    compile:impl FnOnce(&str,&str)->Result<Vec<u32>,String>)->Result<Arc<[u32]>,String>{
    {
        let mut cache=cache.lock().unwrap_or_else(|e|e.into_inner());
        if let Some(words)=cache.lookup(&source,entry){return Ok(words);}
    }
    // Never hold the cache mutex while invoking Naga. Invalid sources are
    // not admitted, and eviction cannot invalidate an in-use Arc.
    let words:Arc<[u32]>=compile(&source,entry)?.into();
    Ok(cache.lock().unwrap_or_else(|e|e.into_inner()).admit(source,entry,words))
}

pub(super) fn get_or_compile(source:String,entry:&str,
    compile:impl FnOnce(&str,&str)->Result<Vec<u32>,String>)->Result<Arc<[u32]>,String>{
    static CACHE:OnceLock<Mutex<ShaderCache>>=OnceLock::new();
    cached_compile(CACHE.get_or_init(||Mutex::new(ShaderCache::new(MAX_ENTRIES,MAX_PAYLOAD_BYTES))),
        source,entry,compile)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_source_and_entry_hits_skip_compilation_and_keep_leases(){
        let cache=Mutex::new(ShaderCache::new(2,128));
        let a=cached_compile(&cache,"shader".into(),"a",|_,_|Ok(vec![1,2])).unwrap();
        let b=cached_compile(&cache,"shader".into(),"b",|_,_|Ok(vec![3])).unwrap();
        let hit=cached_compile(&cache,"shader".into(),"a",|_,_|panic!("recompiled hit")).unwrap();
        assert!(Arc::ptr_eq(&a,&hit));
        let other=cached_compile(&cache,"changed".into(),"a",|_,_|Ok(vec![4])).unwrap();
        assert_eq!(&*other,&[4]);
        let mut c=cache.lock().unwrap();
        assert!(c.lookup("shader","b").is_none());
        assert!(Arc::ptr_eq(&a,&c.lookup("shader","a").unwrap()));
        assert_eq!(&*b,&[3]); // eviction cannot invalidate an in-use shader
        assert_eq!(c.entries.len(),2);
    }
    #[test]
    fn byte_budget_oversize_errors_and_duplicate_admission(){
        let cache=Mutex::new(ShaderCache::new(8,20));
        let a=cached_compile(&cache,"a".into(),"x",|_,_|Ok(vec![1,2])).unwrap();
        let large=cached_compile(&cache,"large".into(),"x",|_,_|Ok(vec![0;20])).unwrap();
        assert_eq!(large.len(),20);
        assert!(cached_compile(&cache,"bad".into(),"x",|_,_|Err("invalid".into())).is_err());
        let mut c=cache.lock().unwrap();
        assert_eq!(c.entries.len(),1);
        assert!(c.lookup("large","x").is_none());
        assert!(c.lookup("bad","x").is_none());
        let duplicate=c.admit("a".into(),"x",vec![9].into());
        assert!(Arc::ptr_eq(&a,&duplicate));
        assert_eq!(c.bytes,10);
        c.admit("b".into(),"x",vec![3,4,5].into());
        assert_eq!(c.bytes,14);
        assert!(c.lookup("a","x").is_none());
    }
}

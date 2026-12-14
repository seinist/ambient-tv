//! Bounded optional AHB timing. Pure CPU policy, also exercised in host CI.
use std::sync::{Mutex,atomic::{AtomicBool,Ordering}};
use std::time::{Duration,Instant};
const REPORT_LIMIT:u32=20;
const JOBS_PER_REPORT:u32=240;

#[derive(Default)]
struct Acc{jobs:u32,claim:Duration,import:Duration,output:Duration,fences:Duration,submit:Duration,
    max_import:Duration,max_submit:Duration,hits:u32,misses:u32,reports:u32}

pub(crate) struct StageTiming{finished:AtomicBool,acc:Mutex<Option<Acc>>}
impl StageTiming{
    pub(crate) const fn new()->Self{
        Self{finished:AtomicBool::new(false),acc:Mutex::new(None)}
    }
    pub(crate) fn start(&self)->Option<Instant>{
        (!self.finished.load(Ordering::Acquire)).then(Instant::now)
    }
    fn with<R>(&self,f:impl FnOnce(&mut Acc)->R)->Option<R>{
        if self.finished.load(Ordering::Acquire){return None;}
        let mut acc=self.acc.lock().ok()?;
        // Another submit may have exhausted the budget before this lock.
        if self.finished.load(Ordering::Acquire){return None;}
        Some(f(acc.get_or_insert_with(Acc::default)))
    }
    pub(crate) fn record_cache(&self,hit:bool){
        let _=self.with(|a|if hit{a.hits+=1}else{a.misses+=1});
    }
    pub(crate) fn record_new(&self,claim:Duration,import:Duration,output:Duration,fences:Duration){
        let _=self.with(|a|{a.claim+=claim;a.import+=import;a.output+=output;a.fences+=fences;a.max_import=a.max_import.max(import);});
    }
    pub(crate) fn record_submit(&self,submit:Duration)->Option<String>{
        self.with(|a|{
            a.jobs+=1;a.submit+=submit;a.max_submit=a.max_submit.max(submit);
            if a.jobs<JOBS_PER_REPORT{return None;}
            let n=f64::from(a.jobs);
            let ms=|d:Duration|d.as_secs_f64()*1000.0/n;
            let line=format!("AHB job timing over {} jobs: claim={:.2} import={:.2} (max {:.2}) output={:.2} \
                fences={:.2} record+submit={:.2} (max {:.2}) ms; source cache hits={} misses={}",
                a.jobs,ms(a.claim),ms(a.import),a.max_import.as_secs_f64()*1000.0,ms(a.output),ms(a.fences),
                ms(a.submit),a.max_submit.as_secs_f64()*1000.0,a.hits,a.misses);
            let reports=a.reports+1;
            *a=Acc{reports,..Acc::default()};
            if reports>=REPORT_LIMIT{self.finished.store(true,Ordering::Release);}
            Some(line)
        }).flatten()
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_report_limit_stops_clocks_and_all_accumulation(){
        let timing=StageTiming::new();
        let ms=Duration::from_millis(1);
        for report in 0..REPORT_LIMIT{
            assert!(timing.start().is_some());
            for job in 0..JOBS_PER_REPORT{
                timing.record_cache(job%2==0);
                timing.record_new(ms,ms*2,ms*3,ms*4);
                let result=timing.record_submit(ms*5);
                if job+1==JOBS_PER_REPORT{
                    let line=result.unwrap();
                    assert!(line.contains("240 jobs: claim=1.00 import=2.00 (max 2.00) output=3.00 fences=4.00 record+submit=5.00 (max 5.00) ms; source cache hits=120 misses=120"),"{line}");
                }else{assert!(result.is_none());}
            }
            assert_eq!(timing.acc.lock().unwrap().as_ref().unwrap().reports,report+1);
        }
        // Repeated post-limit calls leave the accumulator frozen.
        for _ in 0..10000{
            assert!(timing.start().is_none());
            timing.record_cache(true);
            timing.record_new(ms,ms,ms,ms);
            assert!(timing.record_submit(ms).is_none());
        }
        let guard=timing.acc.lock().unwrap();
        let a=guard.as_ref().unwrap();
        assert_eq!((a.reports,a.jobs,a.hits,a.misses),(REPORT_LIMIT,0,0,0));
        assert_eq!(a.submit,Duration::ZERO);
    }
    #[test]
    fn concurrent_submitters_cannot_reopen_or_exceed_the_budget(){
        let timing=StageTiming::new();
        let reports=std::sync::atomic::AtomicU32::new(0);
        std::thread::scope(|scope|{
            for _ in 0..8{
                let timing=&timing;
                let reports=&reports;
                scope.spawn(move||for _ in 0..1000{
                    if timing.record_submit(Duration::ZERO).is_some(){
                        reports.fetch_add(1,Ordering::Relaxed);
                    }
                });
            }
        });
        assert_eq!(reports.load(Ordering::Relaxed),REPORT_LIMIT);
        assert!(timing.start().is_none());
        assert_eq!(timing.acc.lock().unwrap().as_ref().unwrap().jobs,0);
    }
}

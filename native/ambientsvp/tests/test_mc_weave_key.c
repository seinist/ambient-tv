/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include <assert.h>
#include "svp_mc_weave_key.h"

int main(void)
{
    int pool=0,other=0;
    SvpMcWeaveKey a={.pool=&pool,.width=1920,.height=540,.format=1,.space=2,.range=1,
        .sar_num=1,.sar_den=1,.tb_num=1,.tb_den=90000,.primaries=1,.transfer=1,.chroma=1,.top=true};
    SvpMcWeaveKey b=a;
    b.tb_num=2;b.tb_den=180000;
    assert(svp_mc_weave_key_equal(&a,&b));
#define DIFFER(field,value) do { b=a;b.field=value;assert(!svp_mc_weave_key_equal(&a,&b)); } while(0)
    DIFFER(pool,&other);DIFFER(width,1280);DIFFER(height,360);DIFFER(format,2);
    DIFFER(space,3);DIFFER(range,2);DIFFER(sar_num,4);DIFFER(sar_den,3);
    DIFFER(tb_num,2);DIFFER(tb_den,0);DIFFER(primaries,2);DIFFER(transfer,2);
    DIFFER(chroma,2);DIFFER(top,false);
#undef DIFFER
    for(int pending=0;pending<2;pending++)for(int audit=0;audit<2;audit++) {
        int64_t pts=-1;
        assert(svp_mc_weave_phase(NULL,NULL,100,pending,100,audit,&pts)==(pending||audit?-1:0));
        assert(svp_mc_weave_phase("1","100",100,pending,100,audit,&pts)==(pending?-1:1));
        assert(svp_mc_weave_phase("2","100",101,pending,100,audit,&pts)==(pending?2:-1));
        assert(svp_mc_weave_phase("2","100",100,pending,100,audit,&pts)==-1);
        assert(svp_mc_weave_phase("2","99",101,pending,100,audit,&pts)==-1);
        const char *invalid[]={"","-1","100x","9223372036854775808","99999999999999999999999999999"};
        for(unsigned i=0;i<sizeof(invalid)/sizeof(*invalid);i++)
            assert(svp_mc_weave_phase("1",invalid[i],100,pending,100,audit,&pts)==-1);
        assert(svp_mc_weave_phase("3","100",100,pending,100,audit,&pts)==-1);
        assert(svp_mc_weave_phase("1",NULL,100,pending,100,audit,&pts)==-1);
        assert(svp_mc_weave_phase(NULL,"100",100,pending,100,audit,&pts)==-1);
    }
    const struct { const char *text; int64_t value; } valid[]={
        {"0",0},{"-0",0},{"+0",0},{" 100",100},
        {"000000000000000000000000000100",100},
        {"999999999999999999",INT64_C(999999999999999999)},
        {"1000000000000000000",INT64_C(1000000000000000000)},
        {"9223372036854775807",INT64_MAX}
    };
    for(unsigned i=0;i<sizeof(valid)/sizeof(*valid);i++) {
        int64_t pts=-1;
        errno=EDOM;
        assert(svp_mc_weave_phase("1",valid[i].text,valid[i].value,false,0,false,&pts)==1);
        assert(pts==valid[i].value && errno==0);
        if(pts<INT64_MAX)
            assert(svp_mc_weave_phase("2",valid[i].text,pts+1,true,pts,false,&pts)==2);
    }
    const char *overflow[]={"9223372036854775808","9999999999999999999","10000000000000000000"};
    for(unsigned i=0;i<sizeof(overflow)/sizeof(*overflow);i++) {
        int64_t pts=-42;
        assert(svp_mc_weave_phase("1",overflow[i],INT64_MAX,false,0,false,&pts)==-1);
        assert(pts==-42 && errno==ERANGE);
    }
    return 0;
}

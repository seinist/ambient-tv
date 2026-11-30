/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../ambient_dovi_tpb_wire.h"
#include <assert.h>
#include <stdio.h>
#include "dovi_patent_vectors.h"
int main(void)
{
    struct ambient_tpb_payload *p=calloc(1,sizeof(*p));assert(p);
    for(size_t i=0;i<sizeof(patent_vectors)/sizeof(*patent_vectors);i++){
        const struct patent_vector *v=&patent_vectors[i];
        assert(ambient_tpb_parse(v->payload,v->bytes,v->bits,1,1,p));
        assert(p->part[0].type==v->type && !p->preferred);
        size_t at=0;
        for(unsigned c=0;c<3;c++){
            const struct ambient_tpb_component *ch=&p->part[0].channel[c];
            for(unsigned k=0;k<ch->count;k++){
                assert(at<v->word_count);
                assert((ch->present[k]?(unsigned)ch->bits[k]:65536u)==v->words[at++]);
            }
        }
        assert(at==v->word_count);
        struct ambient_tpb_wire wire;
        assert(ambient_tpb_wire_decode(v->rpu,v->rpu_bytes,v->format,1,1,&wire)==(v->type==3));
        for(size_t j=0;j<v->point_count;j++){
            const struct patent_point *q=&v->points[j];
            double in[3],out[3];
            for(unsigned c=0;c<3;c++)in[c]=q->in[c]/1023.0;
            assert(ambient_tpb_evaluate(p,0,in,out));
            for(unsigned c=0;c<3;c++)assert(fabs(out[c]-q->out[c])<1e-11);
        }
        uint8_t *bad=malloc(v->rpu_bytes);assert(bad);
        memcpy(bad,v->rpu,v->rpu_bytes);bad[4]^=1;
        assert(!ambient_tpb_wire_decode(bad,v->rpu_bytes,v->format,1,1,&wire));free(bad);
        for(size_t n=1;n<v->bits;n++)assert(!ambient_tpb_parse(v->payload,v->bytes,n,1,1,p));
        printf("%s: %zu independent output vectors\n",v->name,v->point_count);
    }
    for(size_t i=0;i<sizeof(patent_mu)/sizeof(*patent_mu);i++){
        double out;
        assert(ambient_mu_law_inverse(patent_mu[i].code,512,patent_mu[i].mu,1,511,&out));
        assert(fabs(out-patent_mu[i].expected)<1e-11);
    }
    free(p);
    puts("Patent example corpus passed; synthetic, not Dolby qualification");
    return 0;
}

#include "hdr10plus_payload.h"
#include <assert.h>
#include <math.h>

struct writer { uint8_t data[1024]; size_t pos; };
static void put(struct writer *w, unsigned n, uint32_t v) {
    assert(w->pos + n <= sizeof(w->data) * 8);
    for (unsigned i = n; i > 0; --i, ++w->pos)
        w->data[w->pos / 8] |= ((v >> (i - 1)) & 1u) << (7 - w->pos % 8);
}
static void geometry(struct writer *w) {
    put(w,16,10); put(w,16,20); put(w,16,100); put(w,16,200);
    put(w,16,50); put(w,16,100); put(w,8,90);
    put(w,16,20); put(w,16,40); put(w,16,30); put(w,1,0);
}
static void grid(struct writer *w, unsigned n) {
    put(w,5,n); put(w,5,n);
    for (unsigned i=0;i<n*n;++i) put(w,4,i%16);
}
static struct writer fixture(unsigned windows, unsigned grid_size, unsigned saturation) {
    struct writer w = {{0xb5,0,0x3c,0,1,4},48};
    put(&w,8,1); put(&w,2,windows);
    for (unsigned i=1;i<windows;++i) geometry(&w);
    put(&w,27,1000); put(&w,1,grid_size!=0);
    if(grid_size) grid(&w,grid_size);
    for (unsigned i=0;i<windows;++i) {
        put(&w,17,10000+i); put(&w,17,9000); put(&w,17,8000); put(&w,17,2500+i);
        put(&w,4,2); put(&w,7,50); put(&w,17,2000); put(&w,7,99); put(&w,17,9000);
        put(&w,10,100);
    }
    put(&w,1,grid_size!=0);
    if(grid_size) grid(&w,grid_size);
    for (unsigned i=0;i<windows;++i) {
        put(&w,1,1);
        put(&w,12,2048+i); put(&w,12,1024); put(&w,4,2); put(&w,10,300); put(&w,10,700);
        put(&w,1,saturation);
        if(saturation) put(&w,6,8);
    }
    return w;
}
static bool reference_read(struct ambient_hdrplus_bits *r, unsigned n, uint32_t *value)
{
    if (n > 32 || r->pos > r->bits || n > r->bits - r->pos) return false;
    uint32_t v = 0;
    for (unsigned i = 0; i < n; ++i, ++r->pos)
        v = (v << 1) | ((r->data[r->pos / 8] >> (7 - r->pos % 8)) & 1);
    *value = v;
    return true;
}

static void test_bit_reader(void)
{
    uint8_t bytes[8];
    for(unsigned pattern=0;pattern<16;pattern++){
        for(unsigned i=0;i<8;i++) bytes[i]=(uint8_t)((pattern*17)^(i*37));
        for(unsigned bits=0;bits<=64;bits++)
            for(unsigned pos=0;pos<=65;pos++)
                for(unsigned n=0;n<=33;n++){
                    struct ambient_hdrplus_bits a={bytes,bits,pos},b=a;
                    uint32_t x=0xdeadbeef,y=x;
                    bool expected=reference_read(&a,n,&x);
                    bool actual=ambient_hdrplus_read(&b,n,&y);
                    assert(expected==actual && a.pos==b.pos && x==y);
                    if(!actual) assert(b.pos==pos && y==0xdeadbeef);
                }
    }
    /* A zero-bit read needs no backing byte, including at the end. */
    struct ambient_hdrplus_bits empty={NULL,0,0};
    uint32_t value=123;
    assert(ambient_hdrplus_read(&empty,0,&value) && value==0 && empty.pos==0);
    assert(!ambient_hdrplus_read(&empty,1,&value) && value==0 && empty.pos==0);
}

static bool reference_grid(struct ambient_hdrplus_bits *r,
                                        struct ambient_hdrplus_grid *g)
{
    uint32_t rows, cols, value;
    if (!ambient_hdrplus_read(r, 5, &rows) || !ambient_hdrplus_read(r, 5, &cols) ||
        rows < 2 || rows > 25 || cols < 2 || cols > 25) return false;
    g->rows = rows; g->cols = cols;
    for (uint32_t y = 0; y < rows; ++y)
        for (uint32_t x = 0; x < cols; ++x) {
            if (!ambient_hdrplus_read(r, 4, &value)) return false;
            g->values[y][x] = value;
        }
    return true;
}

static void test_grid_reader(void)
{
    for(unsigned rows=0;rows<32;rows++) for(unsigned cols=0;cols<32;cols++)
        for(unsigned offset=0;offset<8;offset++) {
            struct writer w={{0},offset};
            put(&w,5,rows);put(&w,5,cols);
            for(unsigned i=0;i<rows*cols;i++)put(&w,4,(i*7+rows+cols+offset)%16);
            const size_t payload=w.pos-offset;
            // All short header/cell truncations, then sample the long span
            // and include the exact final byte/bit boundaries.
            for(size_t cut=0;cut<=payload;cut+=cut<16||payload-cut<16?1:17){
                struct ambient_hdrplus_bits a={w.data,offset+cut,offset},b=a;
                struct ambient_hdrplus_grid x,y;
                memset(&x,0xa5,sizeof(x));y=x;
                bool expected=reference_grid(&a,&x),actual=ambient_hdrplus_grid(&b,&y);
                assert(expected==actual && a.pos==b.pos && !memcmp(&x,&y,sizeof(x)));
            }
            struct ambient_hdrplus_bits a={w.data,w.pos,offset},b=a;
            struct ambient_hdrplus_grid x,y;
            memset(&x,0xa5,sizeof(x));y=x;
            assert(reference_grid(&a,&x)==ambient_hdrplus_grid(&b,&y));
            assert(a.pos==b.pos && !memcmp(&x,&y,sizeof(x)));
        }
    // A shifted pair at the final physical byte boundary may not overread.
    for(unsigned offset=0;offset<8;offset++){
        struct writer w={{0},offset};
        put(&w,5,2);put(&w,5,3);
        for(unsigned i=0;i<6;i++)put(&w,4,i);
        uint8_t bytes[6];
        size_t size=(w.pos+7)/8;
        assert(size<=sizeof(bytes));
        memcpy(bytes,w.data,size);
        struct ambient_hdrplus_bits r={bytes,w.pos,offset};
        struct ambient_hdrplus_grid g;
        assert(ambient_hdrplus_grid(&r,&g) && r.pos==w.pos);
        assert(g.values[1][2]==5);
    }
}

static bool reference_padding(struct ambient_hdrplus_bits r,bool *canonical)
{
    const size_t remaining = r.bits - r.pos;
    const unsigned align = (8u - (unsigned)(r.pos & 7u)) & 7u;
    *canonical = remaining == align;
    uint32_t v;
    if (remaining && align) { if(!ambient_hdrplus_read(&r,1,&v))return false; }
    while (r.pos < r.bits) { if(!ambient_hdrplus_read(&r,1,&v)||v)return false; }
    return true;
}
static void test_padding_reader(void)
{
    uint8_t bytes[2];
    for(unsigned pattern=0;pattern<65536;pattern++){
        bytes[0]=(uint8_t)pattern;bytes[1]=(uint8_t)(pattern>>8);
        for(size_t pos=0;pos<=16;pos++){
            const struct ambient_hdrplus_bits r={bytes,16,pos};
            bool a=false,b=false;
            bool expected=reference_padding(r,&a);
            bool actual=ambient_hdrplus_padding(&r,&b);
            assert(expected==actual && a==b && r.pos==pos);
        }
    }
    uint8_t legacy[1024]={0};
    for(unsigned pos=0;pos<8;pos++){
        legacy[0]=(uint8_t)(1u<<(7-pos));
        struct ambient_hdrplus_bits r={legacy,sizeof(legacy)*8,pos};
        bool a=false,b=false;
        assert(reference_padding(r,&a)==ambient_hdrplus_padding(&r,&b));
        assert(a==b && !b);
        legacy[sizeof(legacy)-1]=1;
        assert(!ambient_hdrplus_padding(&r,&b));
        legacy[sizeof(legacy)-1]=0;
    }
    const struct ambient_hdrplus_bits empty={NULL,0,0};
    bool canonical=false;
    assert(ambient_hdrplus_padding(&empty,&canonical) && canonical);
}

static void reference_constraints(struct ambient_hdrplus *m,bool canonical_padding)
{
    // Syntax compatibility is independent of checkable metadata validity.
    // Statistics derived from the source pixels cannot be verified here.
    m->metadata_constraints_ok=canonical_padding;
    m->version0_recommended_fraction=m->version==0;
    for(unsigned i=0;i<m->window_count;i++){
        const struct ambient_hdrplus_window *w=&m->windows[i];
        // Legacy v0/2016 values are allowed but separately identified.
        if(w->fraction!=0.f)m->version0_recommended_fraction=false;
        float peak=w->maxscl[0];
        for(unsigned c=1;c<3;c++)if(w->maxscl[c]>peak)peak=w->maxscl[c];
        bool population_ok=w->average<=peak;
        const bool reserved=ambient_hdrplus_reserved_markers(w,m->version);
        for(unsigned j=0;j<w->histogram_count;j++){
            if(reserved&&(j==1||j==2))continue;
            if(w->histogram[j].percentile>peak)population_ok=false;
        }
        if(!population_ok||(m->version==1&&i>0&&w->fraction!=0.f) ||
            !ambient_hdrplus_distribution_ordered(w,m->version) ||
            (w->tone_mapping&&!ambient_hdrplus_curve_monotone(w)))
            m->metadata_constraints_ok=false;
    }
}
static uint32_t constraint_rng=613;
static uint32_t constraint_random(void)
{
    constraint_rng^=constraint_rng<<13;constraint_rng^=constraint_rng>>17;
    constraint_rng^=constraint_rng<<5;return constraint_rng;
}
static void test_constraint_validation(void)
{
    static const uint8_t reserved_percentages[]={1,5,10,25,50,75,90,95,99};
    unsigned accepted=0,rejected=0;
    for(unsigned trial=0;trial<16384;trial++){
        struct ambient_hdrplus m={.version=trial%2,.window_count=1+(trial/2)%3,.target_nits=1000};
        for(unsigned i=0;i<m.window_count;i++){
            struct ambient_hdrplus_window *w=&m.windows[i];
            w->maxscl[0]=0.7f;w->maxscl[1]=0.8f;w->maxscl[2]=0.9f;w->average=0.1f;
            w->histogram_count=trial%16;
            if(trial%5==0)w->histogram_count=9;
            for(unsigned j=0;j<w->histogram_count;j++){
                w->histogram[j].percentage=(j+1)*100/(w->histogram_count+1);
                w->histogram[j].percentile=(j+1)*0.8f/(w->histogram_count+1);
            }
            if(m.version==1 && w->histogram_count==9){
                for(unsigned j=0;j<9;j++)w->histogram[j].percentage=reserved_percentages[j];
                w->histogram[1].percentile=0.f;w->histogram[2].percentile=255.f/100000.f;
            }
            w->tone_mapping=trial%3==0;w->anchor_count=3;
            w->anchors[0]=0.2f;w->anchors[1]=0.5f;w->anchors[2]=0.9f;
            unsigned j=constraint_random()%(w->histogram_count?w->histogram_count:1);
            switch(constraint_random()%16){
            case 0:w->average=1.f;break;
            case 1:w->maxscl[0]=NAN;break;
            case 2:w->histogram[j].percentile=NAN;break;
            case 3:w->histogram[j].percentile=1.f;break;
            case 4:w->histogram[j].percentage=101;break;
            case 5:w->histogram[j].percentage=0;break;
            case 6:w->fraction=0.3f;break;
            case 7:w->anchors[0]=0.99f;w->anchors[1]=0.01f;break;
            case 8:w->histogram[j].percentile=0.f;break;
            case 9:w->maxscl[0]=w->maxscl[1]=w->maxscl[2]=0.f;break;
            default:break;
            }
        }
        struct ambient_hdrplus expected=m;
        bool canonical=trial%11!=0;
        reference_constraints(&expected,canonical);
        ambient_hdrplus_check_constraints(&m,canonical);
        assert(expected.metadata_constraints_ok==m.metadata_constraints_ok);
        assert(expected.version0_recommended_fraction==m.version0_recommended_fraction);
        if(m.metadata_constraints_ok)accepted++;else rejected++;
    }
    assert(accepted && rejected);
}

int main(void) {
    test_constraint_validation();
    test_padding_reader();
    test_grid_reader();
    test_bit_reader();
    struct ambient_hdrplus m;
    for(unsigned windows=1;windows<=3;++windows) {
        for(unsigned grids=0;grids<=2;++grids) {
            for(unsigned saturation=0;saturation<=1;++saturation) {
                struct writer w = fixture(windows,grids==2?25:grids==1?2:0,saturation);
                size_t size = (w.pos + 7) / 8;
                assert(ambient_hdrplus_parse(w.data,size,&m));
                const struct ambient_hdrplus_window *global = &m.windows[0];
                assert(m.version == 1 && m.target_nits == 1000 && global->anchor_count == 2);
                assert(m.window_count == windows);
                assert(!m.version1_constraints_ok);
                assert(m.global_projection == (windows>1 || grids || saturation));
                assert(fabsf(global->maxscl[0] - 0.1f) < 0.00001f);
                assert(global->histogram_count == 2 && global->histogram[1].percentage == 99);
                assert(global->tone_mapping && fabsf(global->average - 0.025f) < 0.00001f);
                for (unsigned i=0;i<windows;++i) {
                    const struct ambient_hdrplus_window *local=&m.windows[i];
                    assert(fabsf(local->maxscl[0]-(10000+i)/100000.0f)<0.000001f);
                    assert(fabsf(local->knee_x-(2048+i)/4095.0f)<0.000001f);
                    assert(local->saturation_mapping==!!saturation);
                    assert(local->saturation_weight==(saturation?8:0));
                    if(i) {
                        assert(local->geometry.left==10 && local->geometry.center_x==50);
                        assert(local->geometry.semimajor_outer==40 && local->geometry.angle==90);
                    }
                }
                unsigned dim=grids==2?25:grids==1?2:0;
                assert(m.targeted_grid.rows==dim && m.mastering_grid.cols==dim);
                if(dim) {
                    assert(m.targeted_grid.values[dim-1][dim-1]==(dim*dim-1)%16);
                    assert(m.mastering_grid.values[dim-1][dim-1]==(dim*dim-1)%16);
                }
                w.data[6]=0;
                assert(ambient_hdrplus_parse(w.data,size,&m) && m.version==0);
                assert(m.metadata_constraints_ok);
                assert(!m.version0_recommended_fraction); // legacy nonzero FBP
                assert(m.version0_recommended_features==(windows==1&&!grids&&!saturation));
                w.data[6]=2;
                assert(!ambient_hdrplus_parse(w.data,size,&m));
                w.data[6]=1;
                // Reject every byte-truncated fixture, including the last local window.
                for(size_t n=0;n<size;++n) assert(!ambient_hdrplus_parse(w.data,n,&m));
                assert(ambient_hdrplus_parse(w.data,size+1,&m));
                assert(!m.metadata_constraints_ok); // historical zero padding is playable, not conforming
                w.data[0] ^= 1; assert(!ambient_hdrplus_parse(w.data,size,&m));
            }
        }
    }
    // Single-window v1 metadata with nine distribution entries and no
    // optional grids/saturation; zero knee endpoints are legal syntax.
    struct writer conforming = {{0xb5,0,0x3c,0,1,4},48};
    put(&conforming,8,1); put(&conforming,2,1);
    put(&conforming,27,1000); put(&conforming,1,0);
    for(unsigned i=0;i<3;i++) put(&conforming,17,10000);
    put(&conforming,17,2500); put(&conforming,4,9);
    const unsigned percentages[]={1,5,10,25,50,75,90,95,99};
    const unsigned distribution[]={0,0,255,1000,2000,3000,4000,5000,9000};
    for(unsigned i=0;i<9;i++){
        put(&conforming,7,percentages[i]); put(&conforming,17,distribution[i]);
    }
    put(&conforming,10,100); put(&conforming,1,0);
    put(&conforming,1,1); put(&conforming,12,0); put(&conforming,12,0);
    put(&conforming,4,0); put(&conforming,1,0);
    assert(ambient_hdrplus_parse(conforming.data,(conforming.pos+7)/8,&m));
    assert(m.version1_constraints_ok && m.windows[0].knee_x==0.f &&
           m.windows[0].knee_y==0.f);
    assert(m.version1_recommended_distribution && m.metadata_constraints_ok);
    // Mutate only a genuine percentile: the reserved 5/10 markers must
    // not participate in CFD ordering or act as scene luminance values.
    const size_t dist_start=48+8+2+27+1+4*17+4;
    struct writer bad=conforming;
    const size_t value_start=dist_start+4*24+7;
    for(unsigned i=0;i<17;i++){
        size_t bit=value_start+i;
        bad.data[bit/8]&=~(1u<<(7-bit%8));
    }
    assert(ambient_hdrplus_parse(bad.data,(bad.pos+7)/8,&m));
    assert(!m.version1_constraints_ok && m.version1_recommended_distribution && !m.metadata_constraints_ok);
    // Legacy metadata can be syntactically valid yet fail the common CFD contract.
    bad.data[6]=0;
    assert(ambient_hdrplus_parse(bad.data,(bad.pos+7)/8,&m));
    assert(!m.metadata_constraints_ok && m.version0_recommended_features);
    // Clear just the fraction on a legacy single-window sample.
    struct writer zero_fraction=fixture(1,0,0);
    zero_fraction.data[6]=0;
    const size_t fraction_start=48+8+2+27+1+4*17+4+2*24;
    for(unsigned i=0;i<10;i++){
        size_t bit=fraction_start+i;
        zero_fraction.data[bit/8]&=~(1u<<(7-bit%8));
    }
    assert(ambient_hdrplus_parse(zero_fraction.data,(zero_fraction.pos+7)/8,&m));
    assert(m.version0_recommended_fraction&&m.version0_recommended_features&&m.metadata_constraints_ok);
    // Projection cannot modify the full private snapshot.
    struct ambient_hdrplus raw={.window_count=1,.version=1,.target_nits=1000};
    struct ambient_hdrplus_window *g=&raw.windows[0],projected;
    g->histogram_count=9;
    for(unsigned i=0;i<9;i++){
        g->histogram[i].percentage=percentages[i];
        g->histogram[i].percentile=distribution[i]/100000.f;
    }
    g->tone_mapping=true;g->knee_x=0.25f;g->knee_y=0.5f;
    assert(ambient_hdrplus_global_projection(&raw,&projected));
    assert(projected.maxscl[0]==0.09f&&projected.maxscl[2]==0.09f);
    assert(projected.tone_mapping&&projected.anchor_count==1&&projected.anchors[0]==0.5f);
    assert(g->maxscl[0]==0.f&&g->anchor_count==0&&g->tone_mapping);
    g->knee_x=0.f;
    assert(ambient_hdrplus_global_projection(&raw,&projected)&&!projected.tone_mapping);
    assert(g->tone_mapping);
    g->knee_x=0.25f;g->anchor_count=4;
    g->anchors[0]=0.99f;g->anchors[1]=0.99f;g->anchors[2]=0.01f;g->anchors[3]=0.01f;
    assert(ambient_hdrplus_global_projection(&raw,&projected)&&!projected.tone_mapping);
    g->histogram[8].percentile=0.f;
    assert(ambient_hdrplus_global_projection(&raw,&projected));
    assert(!projected.histogram_count&&!projected.maxscl[0]&&g->histogram_count==9);
    raw.window_count=0;
    assert(!ambient_hdrplus_global_projection(&raw,&projected));
    struct writer w = fixture(1,1,0);
    assert(!ambient_hdrplus_parse(w.data,(w.pos+7)/8,&m)); // invalid grid dimensions
    w = fixture(0,0,0);
    assert(!ambient_hdrplus_parse(w.data,(w.pos+7)/8,&m));
}

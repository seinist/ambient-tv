/* SPDX-License-Identifier: Apache-2.0 */
#include "svp_ahb_field_reference.h"
#include <assert.h>

#define DIGEST "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
#define HEADER "ambient-ahb-fields-v1 128 96 2\n"
static struct svp_field_reference *parse(const char *text)
{
    FILE *f=tmpfile();assert(f);
    assert(fputs(text,f)>=0);rewind(f);
    struct svp_field_reference *r=svp_field_reference_read(f);
    fclose(f);return r;
}
int main(void)
{
    struct svp_field_reference *r=parse(HEADER "0 T " DIGEST "\n40000 B " DIGEST "\n");
    assert(r && r->count==2);
    const struct svp_field_entry *first=svp_field_reference_find(r,0,128,96);
    const struct svp_field_entry *second=svp_field_reference_find(r,40000,128,96);
    assert(first && first->top_first && first->digest[0]==1 && first->digest[31]==0xef);
    assert(second && !second->top_first);
    assert(!svp_field_reference_find(r,39999,128,96));
    assert(!svp_field_reference_find(r,40000,128,92));
    free(r);
    assert(!parse(HEADER "0 T " DIGEST "\n0 B " DIGEST "\n"));
    assert(!parse(HEADER "40000 T " DIGEST "\n0 B " DIGEST "\n"));
    assert(!parse(HEADER "0 T " DIGEST "\n92233720368547758080 B " DIGEST "\n"));
    assert(!parse(HEADER "0 T " DIGEST "\n40000 P " DIGEST "\n"));
    assert(!parse(HEADER "0 T " DIGEST "\n40000 B abc\n"));
    assert(!parse(HEADER "0 T " DIGEST "\n40000 B " DIGEST "\nextra\n"));
    assert(!parse("ambient-ahb-fields-v1 99999999999999999 96 1\n"));
    assert(!parse("ambient-ahb-fields-v1 128 98 1\n"));
    return 0;
}

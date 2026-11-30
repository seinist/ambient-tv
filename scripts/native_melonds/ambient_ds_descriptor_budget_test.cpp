// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_descriptor_budget.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds::vk;
int main(){
    unsigned count=0;
    for(unsigned sets=0;sets<8;++sets)for(unsigned uniforms=0;uniforms<8;++uniforms)
      for(unsigned images=0;images<8;++images){
        DescriptorBudget budget;budget.initialize({sets,uniforms,images});
        for(unsigned s=0;s<9;++s)for(unsigned u=0;u<9;++u)for(unsigned i=0;i<9;++i){
            budget.recycle();
            const bool fits=s<=sets&&u<=uniforms&&i<=images;
            assert(budget.fits({s,u,i})==fits&&budget.record({s,u,i})==fits);
            const auto used=budget.used();
            assert(used.sets==(fits?s:0)&&used.uniforms==(fits?u:0)&&used.images==(fits?i:0));
            const bool pressure=fits&&((s&&2*s>=sets)||(u&&2*u>=uniforms)||(i&&2*i>=images));
            assert(budget.pressured()==pressure);
            assert(!budget.record({UINT64_MAX,0,0}));
            assert(budget.used().sets==used.sets);
            ++count;
        }
      }
    DescriptorBudget scene;scene.initialize({4096,8192,16384});
    const DescriptorCounts reserve{2052,2052,6156};
    assert(scene.record({2047,4000,8000})&&!scene.pressured()&&!scene.fits(reserve));
    scene.recycle();assert(scene.fits(reserve)&&!scene.pressured());
    assert(scene.record(reserve)&&scene.pressured());
    std::printf("PASS %u independent descriptor budget configurations plus 3D reserve\n",count);
}

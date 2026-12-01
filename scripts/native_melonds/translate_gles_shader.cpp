// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_gles_contract.h"
#include <fstream>
#include <iostream>
#include <iterator>

int main(int argc, char** argv) {
    // All candidate files use the exact same translator as the core.
    if (argc < 3 || argc > 5) return 2;
    std::ifstream input(argv[1]);
    if (!input) return 2;
    std::string source((std::istreambuf_iterator<char>(input)), {});
    const bool fragment = argc > 3;
    if (std::string(argv[2]) == "wbuffer") {
        const auto line = source.find('\n');
        if (line == std::string::npos) return 2;
        source.insert(line+1,"#define WBuffer\n");
    } else if (std::string(argv[2]) != "normal") return 2;
    std::string result;
    using ambient::melonds::glesShader;
    const bool valid = argc == 5 ? glesShader(source,fragment,{{argv[3],0},{argv[4],1}},result)
                     : argc == 4 ? glesShader(source,fragment,{{argv[3],0}},result)
                                 : glesShader(source,false,{},result);
    if (!valid) {
        std::cerr << "Unsupported shader declaration: " << argv[1] << '\n';
        return 1;
    }
    std::cout << result;
}

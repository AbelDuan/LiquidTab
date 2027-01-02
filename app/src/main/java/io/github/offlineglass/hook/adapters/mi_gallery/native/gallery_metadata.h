#pragma once

// Cache only the result of lossless decompression. No selected symbols,
// addresses, version mapping or ready-to-use renderer survive a launch.
namespace gallery::metadata {
using namespace home_engine;
constexpr size_t limit=8*1024*1024;
struct Record { uint32_t input,output,checksum; };
inline const Section* source(const Elf& elf) {
    auto* d=elf.named(".gnu_debugdata");
    return d && d->size && d->size<=limit && elf.bytes(d->offset,d->size)?d:nullptr;
}
inline bool prepare(FILE* out,const Elf& elf) {
    const auto* d=source(elf);
    if (!out || !d) return false;
    std::vector<unsigned char> bytes(limit);
    xz_crc32_init(); xz_crc64_init();
    auto* decoder=xz_dec_init(XZ_SINGLE,0);
    if (!decoder) return false;
    xz_buf buf{};
    buf.in=elf.at(d->offset); buf.in_size=d->size;
    buf.out=bytes.data(); buf.out_size=bytes.size();
    auto result=xz_dec_run(decoder,&buf);
    xz_dec_end(decoder);
    if (result!=XZ_STREAM_END || buf.in_pos!=d->size || !buf.out_pos) return false;
    bytes.resize(buf.out_pos);
    Elf expanded;
    if (!expanded.open(bytes)) return false;
    Record record{uint32_t(d->size),uint32_t(bytes.size()),xz_crc32(bytes.data(),bytes.size(),0)};
    return fwrite(&record,sizeof(record),1,out)==1 && fwrite(buf.in,1,d->size,out)==d->size &&
        fwrite(bytes.data(),1,bytes.size(),out)==bytes.size() && !fflush(out);
}
inline bool read(FILE* file,const Elf& elf,const std::unordered_set<std::string>& needed,
                 std::unordered_map<std::string,Definition>& definitions) {
    const auto* d=source(elf);
    Record r{};
    if (!file || !d || fread(&r,sizeof(r),1,file)!=1 || r.input!=d->size ||
        !r.output || r.output>limit) return false;
    std::vector<unsigned char> bytes(std::max(r.input,r.output));
    if (fread(bytes.data(),1,r.input,file)!=r.input || memcmp(bytes.data(),elf.at(d->offset),r.input) ||
        fread(bytes.data(),1,r.output,file)!=r.output || fgetc(file)!=EOF) return false;
    bytes.resize(r.output);
    Elf expanded;
    xz_crc32_init();
    if (xz_crc32(bytes.data(),bytes.size(),0)!=r.checksum || !expanded.open(bytes)) return false;
    // Same conflict rule as engine_metadata. The current ELF is always
    // visited, and every renderer contract below is still re-validated.
    std::unordered_set<std::string> ambiguous;
    auto visit=[&](const char* raw,Definition value){
        auto name=canonical(raw);
        if (!needed.count(name)) return;
        auto [it,added]=definitions.emplace(name,value);
        const auto& old=it->second;
        if (!added && (old.address!=value.address || old.size!=value.size || old.kind!=value.kind))
            ambiguous.insert(name);
    };
    elf.visit_definitions(visit,true);
    expanded.visit_definitions(visit);
    for (const auto& name:ambiguous) definitions.erase(name);
    return true;
}
}

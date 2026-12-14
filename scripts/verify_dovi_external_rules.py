#!/usr/bin/env python3
"""Compare independently decoded Dolby codewords with candidate rules.

The oracle JSON must be transcribed/exported from an independent reference
decoder or licensed verifier. It is not a trusted signature. This tool
never generates an allowlist or enables a production policy.
"""
import argparse
from fractions import Fraction
from itertools import product
import json
import math
from pathlib import Path
import struct
from audit_dovi_reference import inspect, digest

WIDTHS = {0:(3,6),1:(4,7),2:(5,8),3:(5,10)}

def bits(raw, offset, width):
    if type(offset) is not int or type(width) is not int or width < 1 or width > 64:
        raise ValueError("Invalid bit range")
    if offset < 25 or offset+width > (len(raw)-5)*8:
        raise ValueError("Bit range outside RPU data")
    value = 0
    for i in range(offset,offset+width):
        value = (value<<1)|((raw[i//8]>>(7-i%8))&1)
    return value

def frac(x):
    return Fraction(str(x))

def decode(word, kind, bias, subnormal, implicit_one, reserve_max):
    e,m = WIDTHS[kind]
    exp = (word>>m)&((1<<e)-1)
    mant = word&((1<<m)-1)
    if reserve_max and exp == (1<<e)-1:
        return None
    v = Fraction(mant,1<<m)
    power = exp-bias
    if subnormal and not exp:
        power += 1
    elif implicit_one:
        v += 1
    return (-1 if word>>(e+m) else 1)*v*Fraction(2)**power

def unique_policy(kind, values):
    e,m=WIDTHS[kind]
    unique=dict(values)
    if len(unique)!=len(values):
        raise ValueError("Duplicate float codewords")
    exps={(word>>m)&((1<<e)-1) for word in unique}
    signs={word>>(e+m) for word in unique}
    if len(unique)<8 or signs!={0,1} or not {0,1,(1<<e)-2,(1<<e)-1}<=exps:
        raise ValueError("Insufficient independent exponent/sign coverage")
    expected={word:None if val is None else frac(val) for word,val in values}
    candidates=[]
    for bias,subnormal,implicit_one,reserve_max in product(range(-32,65),[False,True],[False,True],[False,True]):
        if all(decode(word,kind,bias,subnormal,implicit_one,reserve_max)==want
               for word,want in expected.items()):
            candidates.append({"bias":bias,"subnormal":subnormal,"implicit_one":implicit_one,
                               "reserve_max_exp":reserve_max})
    if len(candidates)!=1:
        raise ValueError(f"Float type {kind}: {len(candidates)} matching policies; not uniquely verified")
    return candidates[0]

def parameter(raw, item):
    word=bits(raw,item["offset"],item["width"])
    width=item["width"]
    enc=item["encoding"]
    if enc=="uint":
        return Fraction(word)
    if enc=="ue":
        if width%2!=1 or not 1<<(width//2)<=word<1<<(width//2+1):
            raise ValueError("Invalid Exp-Golomb field")
        return Fraction(word-1)
    if enc=="ufixed":
        denom=item["denom"]
        if type(denom) is not int or not 1<=denom<=32:
            raise ValueError("Invalid fixed denominator")
        return Fraction(word,1<<denom)
    if enc=="binary32" and width==32:
        value=struct.unpack(">f",word.to_bytes(4,"big"))[0]
        if math.isfinite(value):
            return Fraction(value)
    raise ValueError("Unsupported or nonfinite parameter representation")

def verify(report, raw, oracle):
    if oracle.get("source_sha256")!=report["source_sha256"] or report["invalid_rpus"]:
        raise ValueError("Reference sample identity/CRC mismatch")
    tool=oracle.get("reference_tool","")
    version=oracle.get("reference_version","")
    if not tool or not version or "ambient" in tool.lower():
        raise ValueError("Independent tool and exact version required")
    paired={p["companion"]["sha256"] for p in report["type3_pairs"] if p["primary"]}
    # The source provides field widths, not a normative numeric policy.
    # Even type 3 (the binary16-shaped format) needs independent evidence.
    groups={}
    for v in oracle.get("float_vectors",[]):
        kind=v["type"]
        e,m=WIDTHS[kind]
        sha=v["rpu_sha256"]
        if sha not in paired:
            raise ValueError("Float vector is not in an actual adjacent Type-3 RPU")
        word=bits(raw[sha],v["offset"],1+e+m)
        if word!=v["word"]:
            raise ValueError("Reference word disagrees with bitstream")
        group=groups.setdefault(kind,{})
        if word in group and group[word]!=v["value"]:
            raise ValueError("Conflicting reference values")
        group[word]=v["value"]
    policies={str(kind):unique_policy(kind,list(values.items())) for kind,values in groups.items()}
    mulaw=[]
    for v in oracle.get("mulaw_vectors",[]):
        sha=v["rpu_sha256"]
        rpu=raw[sha]
        if rpu[1]>>2!=2 or bits(rpu,v["method_offset"],3)!=1:
            raise ValueError("Missing independently identified NLQ_MU_LAW method")
        params=v["parameters"]
        if set(params)!={"offset","mu","xmax","lmax"}:
            raise ValueError("Incomplete independent mu-law parameter record")
        intervals=[(v["method_offset"],v["method_offset"]+3)]
        actual={}
        for name,item in params.items():
            value=parameter(rpu,item)
            if value!=frac(item["value"]):
                raise ValueError("Parameter does not decode to reference value")
            actual[name]=float(value)
            intervals.append((item["offset"],item["offset"]+item["width"]))
        intervals.sort()
        if any(b>c for (_,b),(c,_) in zip(intervals,intervals[1:])):
            raise ValueError("Overlapping parameter fields")
        offset,mu,xmax,lmax=(actual[name] for name in ("offset","mu","xmax","lmax"))
        if not all(map(math.isfinite,(offset,mu,xmax,lmax))) or mu<0 or min(xmax,lmax)<=0:
            raise ValueError("Invalid mu-law parameters")
        samples=v["residual_vectors"]
        normalized=set()
        for code,expected in samples:
            z=(float(code)-offset)/lmax
            if not -1<=z<=1:
                raise ValueError("Reference codeword outside model")
            got=math.copysign(xmax*(math.expm1(abs(z)*math.log1p(mu))/mu if mu else abs(z)),z)
            if not math.isclose(got,float(expected),rel_tol=1e-8,abs_tol=1e-10):
                raise ValueError("Reference residual mismatch")
            normalized.add(z)
        if len(normalized)<5 or not min(normalized)<0<max(normalized) or 0 not in normalized:
            raise ValueError("Insufficient residual sign/zero coverage")
        mulaw.append({"rpu_sha256":sha,"method_offset":v["method_offset"],
                      "checked_residuals":len(normalized),
                      "encodings":{k:x["encoding"] for k,x in params.items()}})
    if not policies and not mulaw:
        raise ValueError("No independent evidence")
    return {"status":"candidate_matches_external_evidence_manual_review_required",
            "source_sha256":report["source_sha256"],"reference_tool":tool,
            "reference_version":version,"float_policies":policies,"mulaw":mulaw,
            "missing_float_types":[k for k in sorted(WIDTHS) if str(k) not in policies],
            "float_policy_scope":"unique_within_tested_bias_and_special_value_model_family_only",
            "manufacturer_conformance":False,
            "mu_law_evidence_present":bool(mulaw)}

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("sample",type=Path)
    p.add_argument("oracle",type=Path)
    p.add_argument("reference_report",type=Path,help="Original independent tool output")
    p.add_argument("--report",type=Path,required=True)
    args=p.parse_args()
    args.report.unlink(missing_ok=True)
    oracle=json.loads(args.oracle.read_text())
    if digest(args.reference_report.read_bytes())!=oracle.get("reference_report_sha256"):
        raise ValueError("Independent report digest mismatch")
    raw={}
    report=inspect(args.sample,oracle["source_sha256"],raw)
    candidate=verify(report,raw,oracle)
    candidate["reference_report_sha256"]=oracle["reference_report_sha256"]
    args.report.write_text(json.dumps(candidate,indent=2)+"\n")

if __name__=="__main__":
    main()

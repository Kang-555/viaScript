#!/usr/bin/env bash
set -euo pipefail

real_tool="$1"
shift
converted=()

convert_path() {
  cygpath -w "$1"
}

for argument in "$@"; do
  case "${argument}" in
    /cygdrive/*|/tmp/*)
      converted+=("$(convert_path "${argument}")")
      ;;
    --sysroot=/cygdrive/*|--sysroot=/tmp/*)
      converted+=("--sysroot=$(convert_path "${argument#--sysroot=}")")
      ;;
    -I*)
      include_path="${argument#-I}"
      if [[ -e "${include_path}" ]]; then
        converted+=("-I$(convert_path "$(readlink -f "${include_path}")")")
      else
        converted+=("${argument}")
      fi
      ;;
    -L*)
      library_path="${argument#-L}"
      if [[ -e "${library_path}" ]]; then
        converted+=("-L$(convert_path "$(readlink -f "${library_path}")")")
      else
        converted+=("${argument}")
      fi
      ;;
    @/cygdrive/*|@/tmp/*)
      converted+=("@$(convert_path "${argument#@}")")
      ;;
    *)
      if [[ "${argument}" != -* && -e "${argument}" ]]; then
        converted+=("$(convert_path "$(readlink -f "${argument}")")")
      else
        converted+=("${argument}")
      fi
      ;;
  esac
done

exec "${real_tool}" "${converted[@]}"

#!/usr/bin/env bash
set -euo pipefail

sudo apt-get update
sudo apt-get install --no-install-recommends -y \
  xvfb xauth mesa-utils mesa-vulkan-drivers vulkan-tools \
  libgl1 libglx-mesa0 libegl1 libgl1-mesa-dri libvulkan1 \
  libx11-6 libxcursor1 libxrandr2 libxinerama1 libxi6 libxxf86vm1 \
  libasound2t64 libopenal1

# 包内实际清单决定路径，避免 Mesa 升级后仍硬编码已改名的 ICD。
mapfile -t lavapipe < <(dpkg-query -L mesa-vulkan-drivers | grep -E '/lvp_icd[^/]*\.json$')
if [[ ${#lavapipe[@]} -ne 1 ]]; then
  printf 'Expected exactly one installed Lavapipe ICD, found %s\n' "${#lavapipe[@]}" >&2
  exit 1
fi

# 不伪造 GL/Vulkan 版本或扩展，能力不足必须让实际客户端启动失败。
# https://docs.mesa3d.org/envvars.html
# https://github.com/KhronosGroup/Vulkan-Loader/blob/main/docs/LoaderDriverInterface.md
{
  printf 'LIBGL_ALWAYS_SOFTWARE=true\n'
  printf 'GALLIUM_DRIVER=llvmpipe\n'
  printf 'VK_DRIVER_FILES=%s\n' "${lavapipe[0]}"
  printf 'XDG_RUNTIME_DIR=%s/openst-xdg\n' "$RUNNER_TEMP"
} >> "$GITHUB_ENV"
install -d -m 700 "$RUNNER_TEMP/openst-xdg"

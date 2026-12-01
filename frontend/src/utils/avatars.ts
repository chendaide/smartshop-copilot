/**
 * 餐饮主题用户/门店头像预设库（磨砂轻质 3D 美食风格，与极光玻璃工作台色调一致）。
 */
export interface AvatarPreset {
  key: string
  label: string
  scene: string
  url: string
}

export const AVATAR_PRESETS: AvatarPreset[] = [
  {
    key: 'food-salad',
    label: '元气轻食碗',
    scene: '轻食餐吧 · 健康沙拉',
    url: '/avatars/food-salad.jpg'
  },
  {
    key: 'food-coffee',
    label: '精品拉花拿铁',
    scene: '咖啡简餐 · 品质烘焙',
    url: '/avatars/food-coffee.jpg'
  },
  {
    key: 'food-boba',
    label: '现制珍珠茶饮',
    scene: '现制茶饮 · 果茶甜品',
    url: '/avatars/food-boba.jpg'
  },
  {
    key: 'food-ramen',
    label: '招牌中式面碗',
    scene: '中式面馆 · 粉面简餐',
    url: '/avatars/food-ramen.jpg'
  },
  {
    key: 'food-croissant',
    label: '法式酥香可颂',
    scene: '烘焙甜品 · 下午茶点',
    url: '/avatars/food-croissant.jpg'
  },
  {
    key: 'food-hotpot',
    label: '元气鲜锅中餐',
    scene: '正餐中餐 · 火锅烧烤',
    url: '/avatars/food-hotpot.jpg'
  },
  {
    key: 'food-dumpling',
    label: '鲜蒸小笼包',
    scene: '早茶点心 · 中式小吃',
    url: '/avatars/food-dumpling.jpg'
  },
  {
    key: 'food-burger',
    label: '招牌厚切汉堡',
    scene: '西式简餐 · 汉堡炸鸡',
    url: '/avatars/food-burger.jpg'
  },
  {
    key: 'food-sushi',
    label: '三文鱼寿司',
    scene: '日式料理 · 轻餐刺身',
    url: '/avatars/food-sushi.jpg'
  },
  {
    key: 'food-bbq',
    label: '元气炭火烤串',
    scene: '烧烤夜宵 · 精酿酒馆',
    url: '/avatars/food-bbq.jpg'
  },
  {
    key: 'food-cake',
    label: '草莓奶油蛋糕',
    scene: '蛋糕甜品 · 下午茶点',
    url: '/avatars/food-cake.jpg'
  },
  {
    key: 'food-prawn',
    label: '鲜香招牌大虾',
    scene: '海鲜大排档 · 川湘正餐',
    url: '/avatars/food-prawn.jpg'
  }
]

const PRESET_MAP = new Map(AVATAR_PRESETS.map((item) => [item.key, item]))

/**
 * 根据门店业态推导默认餐饮头像标识（当用户尚未手动挑选头像时使用）。
 */
export function resolveDefaultAvatarKey(industryType?: string | null): string {
  const industry = (industryType || '').trim()
  if (industry.includes('面') || industry.includes('粉')) return 'food-ramen'
  if (industry.includes('茶') || industry.includes('饮')) return 'food-boba'
  if (industry.includes('蛋糕') || industry.includes('甜品')) return 'food-cake'
  if (industry.includes('烘焙') || industry.includes('面包')) return 'food-croissant'
  if (industry.includes('烧烤') || industry.includes('烤串')) return 'food-bbq'
  if (industry.includes('虾') || industry.includes('夜宵') || industry.includes('海鲜')) return 'food-prawn'
  if (industry.includes('日料') || industry.includes('寿司')) return 'food-sushi'
  if (industry.includes('汉堡') || industry.includes('快餐')) return 'food-burger'
  if (industry.includes('包子') || industry.includes('早茶') || industry.includes('点心')) return 'food-dumpling'
  if (industry.includes('火锅') || industry.includes('中餐') || industry.includes('川')) return 'food-hotpot'
  if (industry.includes('轻食') || industry.includes('沙拉')) return 'food-salad'
  return 'food-coffee'
}

/**
 * 解析当前生效的头像标识（仅返回预设库中的合法 key）。
 */
export function resolveActiveAvatarKey(avatarKey?: string | null, industryType?: string | null): string {
  if (avatarKey && PRESET_MAP.has(avatarKey)) {
    return avatarKey
  }
  return resolveDefaultAvatarKey(industryType)
}

/**
 * 获取当前应展示的头像静态资源路径。
 */
export function resolveUserAvatarUrl(avatarKey?: string | null, industryType?: string | null): string {
  const key = resolveActiveAvatarKey(avatarKey, industryType)
  return PRESET_MAP.get(key)?.url || AVATAR_PRESETS[0].url
}

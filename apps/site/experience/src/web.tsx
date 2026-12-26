import { useEffect, useRef, useState } from 'react'
import {
  ArrowRight,
  ArrowUpRight,
  ChevronRight,
  Download,
  Menu,
  Monitor,
  Plus,
  Smartphone,
  UserRound,
  X,
} from 'lucide-react'
import { Brand, features, featureIcons, type OS, OSIcon } from './art'
import { Showcase } from './showcase'
import { useOrbit } from './state'
import { art, topics, homeID, isWebsite } from './data'

const nav = [
  ['home', '首页'],
  ['features', '产品功能'],
  ['scenes', '应用场景'],
  ['download', '下载中心'],
  ['help', '帮助中心'],
]
export const systems: OS[] = ['Windows', 'macOS', 'Linux', 'Android', 'iOS']
const scenarios = [
  {
    tab: '远程办公',
    title: '路上也能接着做',
    desc: '人在高铁上，方案还在工作室。连上办公电脑，打开项目资料，接着完成出发前的工作。',
    image: 'train',
    alt: '在行驶的高铁上使用笔记本连接工作室的电脑',
    action: '连接工作室的 Mac',
  },
  {
    tab: '协助家人',
    title: '隔着屏幕，手把手教',
    desc: '家里电脑遇到小问题，电话里总说不明白。输入家人提供的临时验证码，和他们一起看看屏幕。',
    image: 'family',
    alt: '家人一边看着笔记本电脑一边用手机沟通',
    action: '体验远程协助',
  },
  {
    tab: '临时取文件',
    title: '忘带的文件，随时取',
    desc: '到了咖啡馆才发现，旅行计划还在电脑里。打开手机，找到那份文件，直接传到手边。',
    image: 'cafe',
    alt: '年轻女士在室外用手机查看资料',
    action: '取回旅行计划',
  },
]
export function Site() {
  const { go, modal, setModal, request, primary, byID, route, enterDual, hasSessionHint } = useOrbit()
  const [active, setActive] = useState('home')
  const [menu, setMenu] = useState(false)
  const menuToggle = useRef<HTMLButtonElement>(null)
  const navigation = useRef<HTMLElement>(null)
  const [scene, setScene] = useState(0)
  const [faq, setFAQ] = useState<number | null>(0)
  const [elevated, setElevated] = useState(false)
  const selected = scenarios[scene]
  const accountLabel = hasSessionHint ? '账号中心' : '账号登录'
  const openSection = (id: string) => {
    if (menu) menuToggle.current?.focus({ preventScroll: true })
    setMenu(false)
    if (id === 'download') {
      setModal({ type: 'download' })
      return
    }
    const section = document.getElementById('web-' + id)
    if (section) {
      history.replaceState(null, '', '#' + id)
      if (id === 'home')
        window.scrollTo({
          top: 0,
          behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth',
        })
      else
        section.scrollIntoView({
          behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth',
        })
      setActive(id)
    }
  }
  useEffect(() => {
    const onScroll = () => {
      setElevated(window.scrollY > 15)
      let id = 'home'
      for (const [key] of nav) {
        const el = document.getElementById('web-' + key)
        if (el && el.getBoundingClientRect().top < Math.min(155, window.innerHeight * 0.32)) id = key
      }
      if (scrollY + innerHeight >= document.documentElement.scrollHeight - 20) id = 'help'
      setActive(id)
    }
    const esc = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && menuToggle.current?.getAttribute('aria-expanded') === 'true') {
        setMenu(false)
        menuToggle.current.focus()
      }
    }
    window.addEventListener('scroll', onScroll, { passive: true })
    window.addEventListener('keydown', esc)
    const frame = requestAnimationFrame(() => {
      document.getElementById('web-' + route.tab)?.scrollIntoView({ behavior: 'instant' })
      onScroll()
    })
    return () => {
      cancelAnimationFrame(frame)
      window.removeEventListener('scroll', onScroll)
      window.removeEventListener('keydown', esc)
    }
  }, [route])
  useEffect(() => {
    if (!menu) return
    const wide = matchMedia('(min-width: 851px)')
    const collapse = () => setMenu(false)
    navigation.current?.querySelector('button')?.focus({ preventScroll: true })
    wide.addEventListener('change', collapse)
    return () => wide.removeEventListener('change', collapse)
  }, [menu])
  function startScene() {
    if (scene === 0) request(primary, 'control', false, 'pc')
    if (scene === 1) request(byID(homeID)!, 'control', true, 'pc')
    if (scene === 2) setModal({ type: 'transfer', device: primary, from: 'app', select: 'deck' })
  }
  return (
    <div className="site" inert={!!modal} aria-hidden={modal ? true : undefined}>
      <a
        href="#workspace"
        className="skip-link"
        onClick={(e) => {
          e.preventDefault()
          document.getElementById('workspace')?.focus()
        }}
      >
        跳到主要内容
      </a>
      <header
        className={'site-header' + (elevated ? ' shadow-header' : '')}
        onBlur={(e) => {
          if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) setMenu(false)
        }}
      >
        <div className="web-wrap site-h-inner">
          <Brand />
          <nav
            ref={navigation}
            id="site-navigation"
            className={menu ? 'site-nav shown' : 'site-nav'}
            aria-label="官网导航"
          >
            {nav.map(([id, name]) => (
              <button
                key={id}
                aria-current={active === id ? 'page' : undefined}
                className={active === id ? 'on' : ''}
                onClick={() => openSection(id)}
              >
                {name}
              </button>
            ))}
            {isWebsite && (
              <a className="nav-account" href="/guide/">
                使用教程
              </a>
            )}
          </nav>
          <div className="site-h-actions">
            {isWebsite && (
              <a className="header-account" href="/account/" aria-label={accountLabel}>
                <UserRound size={17} />
                <span>{accountLabel}</span>
              </a>
            )}
            <button
              className="btn primary try-btn"
              onClick={() => {
                setMenu(false)
                if (window.innerWidth >= 960) enterDual()
                else request(primary, 'control', false, 'app')
              }}
            >
              在线体验
              <ArrowUpRight size={17} strokeWidth={2.4} />
            </button>
            <button
              ref={menuToggle}
              className="mobile-toggle icon-btn"
              aria-controls="site-navigation"
              aria-expanded={menu}
              aria-label={menu ? '收起导航' : '展开导航'}
              onClick={() => setMenu(!menu)}
            >
              {menu ? <X /> : <Menu />}
            </button>
          </div>
        </div>
      </header>
      {menu && <div className="nav-mask" aria-hidden="true" onClick={() => setMenu(false)} />}
      <main id="workspace" tabIndex={-1}>
        <section id="web-home" className="hero">
          <div className="hero-sky" aria-hidden="true">
            <img src={art.peak} alt="" width="1586" height="992" />
          </div>
          <div className="web-wrap hero-layout">
            <div className="hero-copy">
              <div className="eyebrow">千里目远程桌面</div>
              <h1>
                随时回到
                <br />
                你的电脑
              </h1>
              <p>
                用手机或电脑访问远程桌面，
                <br />
                接着工作、取回文件，或帮家人解决问题。
              </p>
              <div className="hero-actions">
                <button className="btn primary" onClick={() => setModal({ type: 'download' })}>
                  <Download size={18} />
                  下载客户端
                </button>
                <button className="btn secondary try-pc" onClick={() => go('pc')}>
                  <Monitor size={18} />
                  体验 PC 客户端
                </button>
                <button className="btn secondary try-mobile" onClick={() => go('app')}>
                  <Smartphone size={18} />
                  体验手机 App
                </button>
              </div>
              <div className="os-line" role="group" aria-label="选择客户端平台">
                {systems
                  .filter((os) => os !== 'iOS')
                  .map((os) => (
                    <button
                      key={os}
                      aria-label={`选择 ${os} 客户端`}
                      onClick={() => setModal({ type: 'download', os })}
                    >
                      <OSIcon os={os} size={17} />
                      {os}
                    </button>
                  ))}
              </div>
            </div>
            <Showcase />
          </div>
        </section>
        <section id="web-features" className="features web-wrap" aria-label="产品功能">
          {features.map((f, i) => {
            const Icon = featureIcons[i]
            return (
              <button onClick={() => setModal({ type: 'feature', index: i })} className="feature" key={i}>
                <Icon className="feature-icon" aria-hidden="true" size={28} />
                <span>
                  <strong>{f.name}</strong>
                  <small>{f.desc}</small>
                </span>
                <ChevronRight className="more-icon" size={17} />
              </button>
            )
          })}
        </section>
        <section id="web-scenes" className="scenes">
          <div className="web-wrap">
            <div className="scene-head">
              <h2>换个地方，继续手头的事</h2>
              <div className="scene-tabs" role="group" aria-label="选择应用场景">
                {scenarios.map((s, i) => (
                  <button aria-pressed={scene === i} onClick={() => setScene(i)} key={s.tab}>
                    {s.tab}
                  </button>
                ))}
              </div>
            </div>
            <div className="scenario" key={scene} aria-live="polite">
              <img src={art[selected.image]} loading="lazy" width="1536" height="1024" alt={selected.alt} />
              <div className="scenario-copy">
                <div className="eyebrow">{selected.tab}</div>
                <h3>{selected.title}</h3>
                <p>{selected.desc}</p>
                <button className="link" onClick={startScene}>
                  {scene === 0 ? '体验远程办公' : selected.action}
                  <ArrowRight size={19} />
                </button>
              </div>
            </div>
          </div>
        </section>
        <section id="web-help" className="help web-wrap">
          <div>
            <h2>常见问题</h2>
            {isWebsite ? (
              <a className="link" href="/guide/">
                查看使用教程
                <ArrowRight size={17} />
              </a>
            ) : (
              <button className="link" onClick={() => setModal({ type: 'guide' })}>
                查看体验指南
                <ArrowRight size={17} />
              </button>
            )}
          </div>
          <div>
            {topics.map((topic, i) => (
              <div key={i} className="faq">
                <h3>
                  <button
                    aria-expanded={faq === i}
                    aria-controls={'faq-' + i}
                    onClick={() => setFAQ(faq === i ? null : i)}
                  >
                    {topic.q}
                    <Plus size={21} />
                  </button>
                </h3>
                <p id={'faq-' + i} hidden={faq !== i}>
                  {topic.a.replace('工作室的 Mac', primary.name)}
                </p>
              </div>
            ))}
          </div>
        </section>
        <section className="download-strip">
          <div className="web-wrap">
            <div>
              <h2>开始第一次连接</h2>
              <p>在两台设备上打开千里目，按提示完成授权。</p>
            </div>
            {isWebsite && (
              <a href="/guide/" className="quick-start link">
                阅读使用教程
                <ArrowUpRight size={18} />
              </a>
            )}
            <button className="btn primary" onClick={() => setModal({ type: 'download' })}>
              <Download size={20} />
              下载客户端
            </button>
          </div>
        </section>
      </main>
      <footer className="web-wrap site-footer">
        <Brand small />
        <span>© 2026 千里目</span>
        {isWebsite && (
          <a className="official-account" href="/account/">
            账号中心
          </a>
        )}
        <button onClick={() => setModal({ type: 'about' })}>关于在线体验</button>
        <button onClick={() => openSection('home')}>返回顶部</button>
      </footer>
      {isWebsite && (
        <nav className="web-wrap official-links" aria-label="千里目服务与条款">
          <a href="/download/">下载中心</a>
          <a href="/guide/">使用教程</a>
          <a href="/support/">服务支持</a>
          <a href="/open-source/">开源许可与源码</a>
          <a href="/privacy/">隐私政策</a>
          <a href="/terms/">用户协议</a>
        </nav>
      )}
    </div>
  )
}

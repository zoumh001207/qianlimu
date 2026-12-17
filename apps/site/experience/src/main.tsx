import { createRoot } from 'react-dom/client'
import { useEffect } from 'react'
import { Site } from './web'
import { Provider, useOrbit } from './state'
import { MobileClient } from './app'
import { Switcher } from './common'
import { PcClient } from './client'
import { Overlays } from './overlays'
import { art } from './data'

function Experience() {
  const { route, remote, setExpanded, client, wide } = useOrbit()
  useEffect(() => {
    setExpanded(false)
  }, [route.platform])
  if (route.platform === 'home')
    return (
      <>
        <Site />
        <Overlays />
      </>
    )
  return (
    <div
      className={
        'preview ' +
        client +
        '-mode' +
        (remote ? ' session-mode' : '') +
        (wide ? ' wide-mode' : '') +
        (route.dual ? ' duplex' : '')
      }
    >
      <div className="preview-bg" aria-hidden="true">
        <img src={art.sky} alt="" />
      </div>
      <Switcher />
      {client === 'pc' ? (
        <>
          <PcClient />
          <Overlays />
        </>
      ) : (
        <MobileClient />
      )}
    </div>
  )
}
createRoot(document.getElementById('root')!).render(
  <Provider>
    <Experience />
  </Provider>,
)

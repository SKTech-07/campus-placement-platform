import React from 'react'
import { createRoot } from 'react-dom/client'
import './styles.css'

function App() {
  return <main className="mx-auto max-w-4xl p-8"><h1 className="text-3xl font-semibold">Campus Placement</h1></main>
}

createRoot(document.getElementById('root')).render(<App />)
